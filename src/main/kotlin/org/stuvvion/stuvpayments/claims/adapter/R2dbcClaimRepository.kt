package org.stuvvion.stuvpayments.claims.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.awaitSingle
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.claims.application.ClaimRepository
import org.stuvvion.stuvpayments.claims.domain.Claim
import org.stuvvion.stuvpayments.claims.domain.ClaimContent
import org.stuvvion.stuvpayments.claims.domain.ClaimKind
import org.stuvvion.stuvpayments.claims.domain.ClaimSummary
import org.stuvvion.stuvpayments.shared.adapter.*
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime

class R2dbcClaimRepository(private val db: DatabaseClient) : ClaimRepository {
    override suspend fun responseDays(organizationId: UUID): Int? =
        db.sql("SELECT response_days FROM claim_settings WHERE org_id = :org").bind("org", organizationId).map { r, _ -> r.get("response_days", Int::class.javaObjectType)!! }.awaitOneOrNull()

    override suspend fun saveResponseDays(organizationId: UUID, days: Int) {
        db.sql("INSERT INTO claim_settings (org_id, response_days, last_number) VALUES (:org, :days, 0) ON CONFLICT (org_id) DO UPDATE SET response_days = excluded.response_days")
            .bind("org", organizationId).bind("days", days).fetch().awaitRowsUpdated()
    }

    override suspend fun nextNumber(organizationId: UUID, defaultDays: Int): Long =
        db.sql("INSERT INTO claim_settings (org_id, response_days, last_number) VALUES (:org, :days, 1) ON CONFLICT (org_id) DO UPDATE SET last_number = claim_settings.last_number + 1 RETURNING last_number")
            .bind("org", organizationId).bind("days", defaultDays).map { r, _ -> r.long("last_number") }.awaitSingle()

    override suspend fun insert(claim: Claim) {
        val c = claim.content
        db.sql(
            """INSERT INTO claim (id, org_id, number, obligation_id, kind, claimant, contact, description, happened_on, request, created_by, created_at, due_on)
               VALUES (:id, :org, :number, :obligation, :kind, :claimant, :contact, :description, :happened, :request, :by, :at, :due)""",
        ).bind("id", claim.id).bind("org", claim.organizationId).bind("number", claim.number).bind("obligation", claim.obligationId).bind("kind", c.kind.name).bind("claimant", c.claimant).bind("contact", c.contact)
            .bind("description", c.description).bind("happened", c.happenedOn).bind("request", c.request).bindOrNull("by", claim.createdBy).bind("at", claim.createdAt.utc()).bind("due", claim.dueOn)
            .fetch().awaitRowsUpdated()
    }

    override suspend fun byId(organizationId: UUID, id: UUID): Claim? =
        db.sql("SELECT * FROM claim WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.claim() }.awaitOneOrNull()

    override suspend fun answer(id: UUID, text: String, by: String, at: Instant): Boolean =
        db.sql("UPDATE claim SET answer = :text, answered_by = :by, answered_at = :at WHERE id = :id AND answered_at IS NULL").bind("text", text).bind("by", by).bind("at", at.utc()).bind("id", id)
            .fetch().awaitRowsUpdated() == 1L

    override suspend fun list(organizationId: UUID, answered: Boolean, limit: Int): List<Claim> =
        db.sql("SELECT * FROM claim WHERE org_id = :org AND " + (if (answered) "answered_at IS NOT NULL ORDER BY answered_at DESC" else "answered_at IS NULL ORDER BY due_on, number") + " LIMIT :limit")
            .bind("org", organizationId).bind("limit", limit).map { r, _ -> r.claim() }.flow().toList()

    override suspend fun ofObligation(obligationId: UUID): List<Claim> = db.sql("SELECT * FROM claim WHERE obligation_id = :id ORDER BY number DESC").bind("id", obligationId).map { r, _ -> r.claim() }.flow().toList()

    override suspend fun summary(organizationId: UUID, today: LocalDate, since: Instant): ClaimSummary = db.sql(
        """SELECT (SELECT count(*) FROM claim WHERE org_id = :org AND answered_at IS NULL) AS open,
                  (SELECT count(*) FROM claim WHERE org_id = :org AND answered_at IS NULL AND due_on < :today) AS overdue,
                  count(*) AS received, count(answered_at) AS answered,
                  round(100.0 * count(*) FILTER (WHERE (answered_at AT TIME ZONE 'America/Guayaquil')::date <= due_on) / nullif(count(answered_at), 0))::bigint AS on_time,
                  round(avg(extract(epoch FROM answered_at - created_at)) / 3600, 1)::float8 AS hours
           FROM claim WHERE org_id = :org AND created_at >= :since""",
    ).bind("org", organizationId).bind("today", today).bind("since", since.utc())
        .map { r, _ -> ClaimSummary(r.long("open"), r.long("overdue"), r.long("received"), r.long("answered"), r.longOrNull("on_time")?.toInt(), r.get("hours", Double::class.javaObjectType)) }.awaitSingle()

    override fun export(organizationId: UUID, from: LocalDate, to: LocalDate): Flow<Claim> = db.sql("SELECT * FROM claim WHERE org_id = :org AND created_at >= :from AND created_at < :to ORDER BY number")
        .bind("org", organizationId).bind("from", EcuadorTime.startOf(from).utc()).bind("to", EcuadorTime.startOf(to.plusDays(1)).utc()).map { r, _ -> r.claim() }.flow()

    override suspend fun contactOf(organizationId: UUID, contact: String): List<UUID> =
        db.sql("SELECT DISTINCT obligation_id FROM claim WHERE org_id = :org AND lower(contact) = lower(:contact)").bind("org", organizationId).bind("contact", contact).map { r, _ -> r.uuid("obligation_id") }.flow().toList()

    override suspend fun erase(obligationId: UUID, complete: Boolean) {
        val all = if (complete) ", claimant = 'Datos eliminados', description = '', request = '', answer = CASE WHEN answer IS NOT NULL THEN '' END" else ""
        db.sql("UPDATE claim SET contact = ''$all WHERE obligation_id = :id").bind("id", obligationId).fetch().awaitRowsUpdated()
    }

    private fun Readable.date(name: String) = get(name, LocalDate::class.java)!!

    private fun Readable.claim() = Claim(
        uuid("id"), uuid("org_id"), long("number"), uuid("obligation_id"), ClaimContent(ClaimKind.valueOf(text("kind")), text("claimant"), text("contact"), text("description"), date("happened_on"), text("request")),
        textOrNull("created_by"), instant("created_at"), date("due_on"), textOrNull("answer"), textOrNull("answered_by"), instantOrNull("answered_at"),
    )
}
