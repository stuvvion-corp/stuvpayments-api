package org.stuvvion.stuvpayments.webhooks.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.shared.adapter.*
import org.stuvvion.stuvpayments.webhooks.application.WebhookRepository
import org.stuvvion.stuvpayments.webhooks.domain.Webhook
import org.stuvvion.stuvpayments.webhooks.domain.WebhookDelivery

class R2dbcWebhookRepository(private val db: DatabaseClient) : WebhookRepository {
    override suspend fun find(organizationId: UUID): Webhook? = db.sql("SELECT * FROM webhook WHERE org_id = :org").bind("org", organizationId)
        .map { r, _ -> Webhook(organizationId, r.text("url"), r.text("secret_cipher"), r.bool("active"), r.text("updated_by"), r.instant("updated_at")) }.awaitOneOrNull()

    override suspend fun save(w: Webhook) {
        db.sql(
            """INSERT INTO webhook (org_id, url, secret_cipher, active, updated_by, updated_at) VALUES (:org, :url, :secret, :active, :by, :at)
               ON CONFLICT (org_id) DO UPDATE SET url = excluded.url, secret_cipher = excluded.secret_cipher, active = excluded.active, updated_by = excluded.updated_by, updated_at = excluded.updated_at""",
        ).bind("org", w.organizationId).bind("url", w.url).bind("secret", w.secretCipher).bind("active", w.active).bind("by", w.updatedBy).bind("at", w.updatedAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun insert(d: WebhookDelivery) {
        db.sql("INSERT INTO webhook_delivery (id, org_id, obligation_id, type, payload, created_at, attempts, next_attempt_at) VALUES (:id, :org, :obligation, :type, :payload, :at, 0, :at)")
            .bind("id", d.id).bind("org", d.organizationId).bindOrNull("obligation", d.obligationId).bind("type", d.type).bind("payload", d.payload).bind("at", d.createdAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun claimDue(now: Instant, until: Instant): WebhookDelivery? = db.sql(
        """UPDATE webhook_delivery SET next_attempt_at = :until WHERE id =
             (SELECT id FROM webhook_delivery WHERE next_attempt_at <= :now ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING *""",
    ).bind("until", until.utc()).bind("now", now.utc()).map { r, _ -> r.delivery() }.awaitOneOrNull()

    override suspend fun update(d: WebhookDelivery) {
        db.sql("UPDATE webhook_delivery SET attempts = :attempts, last_status = :status, delivered_at = :delivered, next_attempt_at = :next WHERE id = :id")
            .bind("attempts", d.attempts).bindOrNull("status", d.lastStatus).bindOrNull("delivered", d.deliveredAt?.utc()).bindOrNull("next", d.nextAttemptAt?.utc()).bind("id", d.id).fetch().awaitRowsUpdated()
    }

    override suspend fun deliveries(organizationId: UUID, limit: Int): List<WebhookDelivery> =
        db.sql("SELECT * FROM webhook_delivery WHERE org_id = :org ORDER BY created_at DESC LIMIT :limit").bind("org", organizationId).bind("limit", limit).map { r, _ -> r.delivery() }.flow().toList()

    override suspend fun retry(organizationId: UUID, id: UUID, at: Instant): Boolean =
        db.sql("UPDATE webhook_delivery SET next_attempt_at = :at, attempts = 0 WHERE org_id = :org AND id = :id AND next_attempt_at IS NULL AND payload <> ''")
            .bind("at", at.utc()).bind("org", organizationId).bind("id", id).fetch().awaitRowsUpdated() == 1L

    override suspend fun erase(obligationId: UUID) {
        db.sql("UPDATE webhook_delivery SET payload = '', next_attempt_at = NULL WHERE obligation_id = :id").bind("id", obligationId).fetch().awaitRowsUpdated()
    }

    private fun Readable.delivery() = WebhookDelivery(
        uuid("id"), uuid("org_id"), get("obligation_id", UUID::class.java), text("type"), text("payload"), instant("created_at"), get("attempts", Int::class.javaObjectType)!!,
        get("last_status", Int::class.javaObjectType), instantOrNull("delivered_at"), instantOrNull("next_attempt_at"),
    )
}
