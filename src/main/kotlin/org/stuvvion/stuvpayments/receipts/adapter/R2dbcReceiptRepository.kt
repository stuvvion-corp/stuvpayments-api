package org.stuvvion.stuvpayments.receipts.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.springframework.scheduling.annotation.Scheduled
import org.stuvvion.stuvpayments.receipts.application.Receipt
import org.stuvvion.stuvpayments.receipts.application.ReceiptRepository
import org.stuvvion.stuvpayments.receipts.application.ReceiptService
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcReceiptRepository(private val db: DatabaseClient) : ReceiptRepository {
    override suspend fun insert(r: Receipt, at: Instant) {
        db.sql(
            """INSERT INTO payment_receipt (id, org_id, obligation_id, payment_id, refund, amount_cents, channel, provider_tx, authorization_code, at, attempts, next_attempt_at)
               VALUES (:id, :org, :obligation, :payment, :refund, :amount, :channel, :tx, :auth, :at, 0, :next) ON CONFLICT (payment_id, refund) DO NOTHING""",
        ).bind("id", r.id).bind("org", r.organizationId).bind("obligation", r.obligationId).bind("payment", r.paymentId).bind("refund", r.refund).bind("amount", r.amountCents).bind("channel", r.channel)
            .bindOrNull("tx", r.providerTx).bindOrNull("auth", r.authorizationCode).bind("at", r.at.utc()).bind("next", at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun claimDue(now: Instant, until: Instant): Receipt? = db.sql(
        """UPDATE payment_receipt SET next_attempt_at = :until WHERE id =
             (SELECT id FROM payment_receipt WHERE next_attempt_at <= :now ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING *""",
    ).bind("until", until.utc()).bind("now", now.utc()).map { r, _ -> r.receipt() }.awaitOneOrNull()

    override suspend fun sent(id: UUID, at: Instant) {
        db.sql("UPDATE payment_receipt SET sent_at = :at, attempts = attempts + 1, next_attempt_at = NULL WHERE id = :id").bind("at", at.utc()).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun failed(id: UUID, next: Instant?) {
        db.sql("UPDATE payment_receipt SET attempts = attempts + 1, next_attempt_at = :next WHERE id = :id").bindOrNull("next", next?.utc()).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun abandoned(organizationId: UUID, limit: Int): List<Receipt> =
        db.sql("SELECT * FROM payment_receipt WHERE org_id = :org AND next_attempt_at IS NULL AND sent_at IS NULL ORDER BY at LIMIT :limit").bind("org", organizationId).bind("limit", limit).map { r, _ -> r.receipt() }.flow().toList()

    override suspend fun retry(organizationId: UUID, id: UUID, at: Instant): Boolean =
        db.sql("UPDATE payment_receipt SET attempts = 0, next_attempt_at = :at WHERE org_id = :org AND id = :id AND next_attempt_at IS NULL AND sent_at IS NULL").bind("at", at.utc()).bind("org", organizationId).bind("id", id)
            .fetch().awaitRowsUpdated() == 1L

    private fun Readable.receipt() = Receipt(
        uuid("id"), uuid("org_id"), uuid("obligation_id"), uuid("payment_id"), bool("refund"), long("amount_cents"), text("channel"), textOrNull("provider_tx"), textOrNull("authorization_code"), instant("at"),
        get("attempts", Int::class.javaObjectType)!!,
    )
}

class ReceiptScheduler(private val receipts: ReceiptService) {
    @Scheduled(initialDelayString = "PT20S", fixedDelayString = "PT10S")
    fun run() = runBlocking { receipts.processDue() }
}
