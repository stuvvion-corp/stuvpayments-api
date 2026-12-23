package org.stuvvion.stuvpayments.audit.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.audit.application.AuditRepository
import org.stuvvion.stuvpayments.audit.domain.AuditEvent
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcAuditRepository(private val db: DatabaseClient) : AuditRepository {
    override suspend fun insert(event: AuditEvent) {
        db.sql("INSERT INTO audit_event (org_id, at, actor, email, ip, action, target, status) VALUES (:org, :at, :actor, :email, :ip, :action, :target, :status)")
            .bind("org", event.organizationId).bind("at", event.at.utc()).bind("actor", event.actor).bindOrNull("email", event.email).bind("ip", event.ip)
            .bind("action", event.action).bind("target", event.target).bind("status", event.status).fetch().awaitRowsUpdated()
    }

    override suspend fun page(organizationId: UUID, before: Long?, limit: Int): List<AuditEvent> =
        db.sql("SELECT * FROM audit_event WHERE org_id = :org AND id < :before ORDER BY id DESC LIMIT :limit").bind("org", organizationId).bind("before", before ?: Long.MAX_VALUE)
            .bind("limit", limit).map { r, _ -> r.event() }.flow().toList()

    override fun between(organizationId: UUID, from: Instant, until: Instant): Flow<AuditEvent> =
        db.sql("SELECT * FROM audit_event WHERE org_id = :org AND at >= :from AND at < :until ORDER BY id").bind("org", organizationId).bind("from", from.utc()).bind("until", until.utc())
            .map { r, _ -> r.event() }.flow()

    private fun Readable.event() = AuditEvent(
        long("id"), uuid("org_id"), instant("at"), text("actor"), textOrNull("email"), text("ip"), text("action"), text("target"), get("status", Int::class.javaObjectType)!!,
    )
}
