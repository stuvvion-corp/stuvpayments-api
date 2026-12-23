package org.stuvvion.stuvpayments.invoicing.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.invoicing.application.InvoiceRepository
import org.stuvvion.stuvpayments.invoicing.domain.Invoice
import org.stuvvion.stuvpayments.invoicing.domain.InvoiceStatus
import org.stuvvion.stuvpayments.invoicing.domain.InvoicingSettings
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcInvoiceRepository(private val db: DatabaseClient) : InvoiceRepository {
    override suspend fun settings(organizationId: UUID): InvoicingSettings? = db.sql("SELECT * FROM invoicing_settings WHERE org_id = :org").bind("org", organizationId)
        .map { r, _ -> InvoicingSettings(organizationId, r.bool("enabled"), r.uuid("emission_point_id"), r.text("emission_point"), r.text("updated_by"), r.instant("updated_at")) }.awaitOneOrNull()

    override suspend fun save(settings: InvoicingSettings) {
        db.sql(
            """INSERT INTO invoicing_settings (org_id, enabled, emission_point_id, emission_point, updated_by, updated_at) VALUES (:org, :enabled, :point, :label, :by, :at)
               ON CONFLICT (org_id) DO UPDATE SET enabled = excluded.enabled, emission_point_id = excluded.emission_point_id, emission_point = excluded.emission_point, updated_by = excluded.updated_by, updated_at = excluded.updated_at""",
        ).bind("org", settings.organizationId).bind("enabled", settings.enabled).bind("point", settings.emissionPointId).bind("label", settings.emissionPoint).bind("by", settings.updatedBy)
            .bind("at", settings.updatedAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun insert(invoice: Invoice) {
        db.sql(
            """INSERT INTO invoice (payment_id, org_id, obligation_id, reference, payer_name, amount_cents, channel, status, revision, attempts, next_attempt_at, created_at, updated_at)
               VALUES (:payment, :org, :obligation, :ref, :name, :amount, :channel, :status, :revision, :attempts, :next, :at, :at)""",
        ).bind("payment", invoice.paymentId).bind("org", invoice.organizationId).bind("obligation", invoice.obligationId).bind("ref", invoice.reference).bind("name", invoice.payerName)
            .bind("amount", invoice.amountCents).bind("channel", invoice.channel).bind("status", invoice.status.name).bind("revision", invoice.revision).bind("attempts", invoice.attempts)
            .bindOrNull("next", invoice.nextAttemptAt?.utc()).bind("at", invoice.createdAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun byObligation(organizationId: UUID, obligationId: UUID): Invoice? =
        db.sql("SELECT * FROM invoice WHERE org_id = :org AND obligation_id = :id").bind("org", organizationId).bind("id", obligationId).map { r, _ -> r.invoice() }.awaitOneOrNull()

    override suspend fun byPayment(paymentId: UUID): Invoice? = db.sql("SELECT * FROM invoice WHERE payment_id = :id").bind("id", paymentId).map { r, _ -> r.invoice() }.awaitOneOrNull()

    override suspend fun lock(obligationId: UUID): Invoice? =
        db.sql("SELECT * FROM invoice WHERE obligation_id = :id FOR UPDATE").bind("id", obligationId).map { r, _ -> r.invoice() }.awaitOneOrNull()

    override suspend fun claimDue(now: Instant, until: Instant): Invoice? = db.sql(
        """UPDATE invoice SET next_attempt_at = :until WHERE payment_id =
             (SELECT payment_id FROM invoice WHERE next_attempt_at <= :now ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING *""",
    ).bind("until", until.utc()).bind("now", now.utc()).map { r, _ -> r.invoice() }.awaitOneOrNull()

    override suspend fun update(invoice: Invoice, at: Instant) {
        db.sql(
            """UPDATE invoice SET status = :status, request = :request, revision = :revision, total_cents = :total, external_id = :external, access_key = :access, authorization_number = :number,
                 authorized_at = :authorized, last_error = :error, attempts = :attempts, next_attempt_at = :next, updated_at = :at WHERE payment_id = :payment AND status <> 'CANCELLED'""",
        ).bind("status", invoice.status.name).bindOrNull("request", invoice.request).bind("revision", invoice.revision).bindOrNull("total", invoice.totalCents).bindOrNull("external", invoice.externalId)
            .bindOrNull("access", invoice.accessKey).bindOrNull("number", invoice.authorizationNumber).bindOrNull("authorized", invoice.authorizedAt?.utc()).bindOrNull("error", invoice.lastError)
            .bind("attempts", invoice.attempts).bindOrNull("next", invoice.nextAttemptAt?.utc()).bind("at", at.utc()).bind("payment", invoice.paymentId).fetch().awaitRowsUpdated()
    }

    override suspend fun refunded(obligationId: UUID, at: Instant) {
        db.sql(
            """UPDATE invoice SET refunded_at = :at, updated_at = :at,
                 status = CASE WHEN status IN ('PENDING','NEEDS_DATA') AND request IS NULL THEN 'CANCELLED' ELSE status END,
                 next_attempt_at = CASE WHEN status IN ('PENDING','NEEDS_DATA') AND request IS NULL THEN NULL ELSE next_attempt_at END WHERE obligation_id = :id""",
        ).bind("at", at.utc()).bind("id", obligationId).fetch().awaitRowsUpdated()
    }

    override suspend fun setCreditNote(paymentId: UUID, number: String, at: Instant) {
        db.sql("UPDATE invoice SET credit_note = :number, updated_at = :at WHERE payment_id = :id AND credit_note IS NULL").bind("number", number).bind("at", at.utc()).bind("id", paymentId).fetch().awaitRowsUpdated()
    }

    override suspend fun erase(obligationId: UUID, complete: Boolean) {
        val names = if (complete) ", payer_name = 'Datos eliminados', reference = 'ELIMINADO-' || obligation_id, last_error = NULL" else ""
        // Sin el correo, la solicitud sigue sirviendo para la nota de crédito.
        val clean = if (complete) "NULL" else "(request::jsonb #- '{buyer,email}')::text"
        db.sql("UPDATE invoice SET request = CASE WHEN status = 'PENDING' THEN request ELSE $clean END$names WHERE obligation_id = :id").bind("id", obligationId).fetch().awaitRowsUpdated()
        db.sql("UPDATE credit_note SET request = NULL WHERE status <> 'PENDING' AND payment_id = (SELECT payment_id FROM invoice WHERE obligation_id = :id)").bind("id", obligationId).fetch().awaitRowsUpdated()
    }

    override suspend fun attention(organizationId: UUID, limit: Int): List<Invoice> = db.sql(
        """SELECT * FROM invoice WHERE org_id = :org AND refunded_at IS NULL AND status IN ('NEEDS_DATA','REJECTED')
           UNION ALL SELECT i.* FROM invoice i JOIN credit_note c USING (payment_id) WHERE i.org_id = :org AND c.status IN ('REJECTED','NOT_ALLOWED') AND i.refunded_at IS NOT NULL AND i.credit_note IS NULL
           ORDER BY created_at DESC LIMIT :limit""",
    ).bind("org", organizationId).bind("limit", limit).map { r, _ -> r.invoice() }.flow().toList()

    private fun Readable.int(name: String) = get(name, Int::class.javaObjectType)!!

    private fun Readable.invoice() = Invoice(
        uuid("payment_id"), uuid("org_id"), uuid("obligation_id"), text("reference"), text("payer_name"), long("amount_cents"), text("channel"), instant("created_at"),
        InvoiceStatus.valueOf(text("status")), textOrNull("request"), int("revision"), longOrNull("total_cents"), get("external_id", UUID::class.java), textOrNull("access_key"),
        textOrNull("authorization_number"), instantOrNull("authorized_at"), textOrNull("last_error"), int("attempts"), instantOrNull("next_attempt_at"), instantOrNull("refunded_at"), textOrNull("credit_note"),
    )
}
