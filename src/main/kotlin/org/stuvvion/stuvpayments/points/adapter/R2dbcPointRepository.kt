package org.stuvvion.stuvpayments.points.adapter

import io.r2dbc.spi.Readable
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.awaitSingle
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.points.application.PointRepository
import org.stuvvion.stuvpayments.points.domain.CollectionPoint
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcPointRepository(private val db: DatabaseClient) : PointRepository {
    override suspend fun insert(point: CollectionPoint): Boolean = db.sql(
        """INSERT INTO collection_point (id, org_id, code, name, branch, register, public_token, concept, amount_cents, vat_percent, active, created_at, updated_at)
           VALUES (:id, :org, :code, :name, :branch, :register, :token, :concept, :amount, :vat, :active, :created, :updated) ON CONFLICT (org_id, code) DO NOTHING""",
    ).bind("id", point.id).bind("org", point.organizationId).bind("code", point.code).bind("token", point.publicToken).bind("created", point.createdAt.utc())
        .data(point).fetch().awaitRowsUpdated() == 1L

    override suspend fun update(point: CollectionPoint) {
        db.sql(
            """UPDATE collection_point SET name = :name, branch = :branch, register = :register, concept = :concept, amount_cents = :amount, vat_percent = :vat,
                 active = :active, updated_at = :updated WHERE id = :id""",
        ).bind("id", point.id).data(point).fetch().awaitRowsUpdated()
    }

    private fun DatabaseClient.GenericExecuteSpec.data(p: CollectionPoint) =
        bind("name", p.name).bind("branch", p.branch).bind("register", p.register).bind("concept", p.concept).bindOrNull("amount", p.amountCents)
            .bind("vat", p.vatPercent).bind("active", p.active).bind("updated", p.updatedAt.utc())

    override suspend fun all(organizationId: UUID): List<CollectionPoint> =
        db.sql("SELECT * FROM collection_point WHERE org_id = :org ORDER BY branch, register, name").bind("org", organizationId).map { r, _ -> r.point() }.flow().toList()

    override suspend fun byId(organizationId: UUID, id: UUID): CollectionPoint? =
        db.sql("SELECT * FROM collection_point WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.point() }.awaitOneOrNull()

    override suspend fun byToken(token: String): CollectionPoint? =
        db.sql("SELECT * FROM collection_point WHERE public_token = :token").bind("token", token).map { r, _ -> r.point() }.awaitOneOrNull()

    override suspend fun addCharge(pointId: UUID, organizationId: UUID, obligationId: UUID, at: Instant) {
        db.sql("INSERT INTO point_charge (obligation_id, point_id, org_id, created_at) VALUES (:obligation, :point, :org, :at) ON CONFLICT DO NOTHING")
            .bind("obligation", obligationId).bind("point", pointId).bind("org", organizationId).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun chargesSince(pointId: UUID, since: Instant): Long =
        db.sql("SELECT count(*) AS n FROM point_charge WHERE point_id = :point AND created_at > :since").bind("point", pointId).bind("since", since.utc())
            .map { r, _ -> r.long("n") }.awaitSingle()

    override suspend fun openBefore(before: Instant, limit: Int): List<Pair<UUID, UUID>> =
        db.sql("SELECT org_id, obligation_id FROM point_charge WHERE closed_at IS NULL AND created_at < :before ORDER BY created_at LIMIT :limit")
            .bind("before", before.utc()).bind("limit", limit).map { r, _ -> r.uuid("org_id") to r.uuid("obligation_id") }.flow().toList()

    override suspend fun close(obligationId: UUID, at: Instant) {
        db.sql("UPDATE point_charge SET closed_at = :at WHERE obligation_id = :id").bind("at", at.utc()).bind("id", obligationId).fetch().awaitRowsUpdated()
    }

    private fun Readable.point() = CollectionPoint(
        uuid("id"), uuid("org_id"), text("code"), text("name"), text("branch"), text("register"), text("public_token"), text("concept"), longOrNull("amount_cents"),
        get("vat_percent", BigDecimal::class.java)!!, bool("active"), instant("created_at"), instant("updated_at"),
    )
}
