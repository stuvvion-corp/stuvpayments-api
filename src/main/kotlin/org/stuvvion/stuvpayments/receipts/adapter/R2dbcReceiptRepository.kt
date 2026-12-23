package org.stuvvion.stuvpayments.receipts.adapter

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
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
    ).bind("until", until.utc()).bind("now", now.utc()).map { r, _ ->
        Receipt(r.uuid("id"), r.uuid("org_id"), r.uuid("obligation_id"), r.uuid("payment_id"), r.bool("refund"), r.long("amount_cents"), r.text("channel"), r.textOrNull("provider_tx"), r.textOrNull("authorization_code"),
            r.instant("at"), r.get("attempts", Int::class.javaObjectType)!!)
    }.awaitOneOrNull()

    override suspend fun sent(id: UUID, at: Instant) {
        db.sql("UPDATE payment_receipt SET sent_at = :at, attempts = attempts + 1, next_attempt_at = NULL WHERE id = :id").bind("at", at.utc()).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun failed(id: UUID, next: Instant?) {
        db.sql("UPDATE payment_receipt SET attempts = attempts + 1, next_attempt_at = :next WHERE id = :id").bindOrNull("next", next?.utc()).bind("id", id).fetch().awaitRowsUpdated()
    }
}

class ReceiptScheduler(private val receipts: ReceiptService) {
    @Scheduled(initialDelayString = "PT20S", fixedDelayString = "PT10S")
    fun run() = runBlocking { receipts.processDue() }
}
