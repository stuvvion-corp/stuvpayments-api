package org.stuvvion.stuvpayments.remittance.adapter

import io.r2dbc.spi.Readable
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.remittance.application.RemittanceRepository
import org.stuvvion.stuvpayments.remittance.domain.Beneficiary
import org.stuvvion.stuvpayments.remittance.domain.Direction
import org.stuvvion.stuvpayments.remittance.domain.PayoutMethod
import org.stuvvion.stuvpayments.remittance.domain.Quote
import org.stuvvion.stuvpayments.remittance.domain.Transfer
import org.stuvvion.stuvpayments.remittance.domain.TransferEvent
import org.stuvvion.stuvpayments.remittance.domain.TransferStatus
import org.stuvvion.stuvpayments.shared.adapter.*
import org.stuvvion.stuvpayments.shared.application.SecretCipher

class R2dbcRemittanceRepository(private val db: DatabaseClient, private val cipher: SecretCipher) : RemittanceRepository {
    private fun context(organizationId: UUID, id: UUID) = "remittance:$organizationId:$id"

    override suspend fun insertBeneficiary(beneficiary: Beneficiary) {
        val context = context(beneficiary.organizationId, beneficiary.id)
        db.sql("INSERT INTO remittance_beneficiary (id, org_id, name, country, method, document, account, created_at) VALUES (:id, :org, :name, :country, :method, :document, :account, :at)")
            .bind("id", beneficiary.id).bind("org", beneficiary.organizationId).bind("name", beneficiary.name).bind("country", beneficiary.country).bind("method", beneficiary.method.name)
            .bind("document", cipher.encrypt(beneficiary.document, context)).bindOrNull("account", beneficiary.account?.let { cipher.encrypt(it, context) })
            .bind("at", beneficiary.createdAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun beneficiaries(organizationId: UUID): List<Beneficiary> =
        db.sql("SELECT * FROM remittance_beneficiary WHERE org_id = :org ORDER BY name, id").bind("org", organizationId).map { r, _ -> r.beneficiary() }.flow().toList()

    override suspend fun beneficiary(organizationId: UUID, id: UUID): Beneficiary? =
        db.sql("SELECT * FROM remittance_beneficiary WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.beneficiary() }.awaitOneOrNull()

    override suspend fun hasOpenTransfer(beneficiaryId: UUID): Boolean =
        db.sql("SELECT 1 FROM remittance_transfer t JOIN remittance_quote q ON q.id = t.quote_id WHERE q.beneficiary_id = :id AND t.status IN ('CREATED','SENT','IN_TRANSIT') LIMIT 1")
            .bind("id", beneficiaryId).map { _, _ -> true }.awaitOneOrNull() == true

    override suspend fun eraseBeneficiary(organizationId: UUID, id: UUID) {
        db.sql("UPDATE remittance_beneficiary SET name = 'Datos eliminados', document = :empty, account = NULL WHERE org_id = :org AND id = :id")
            .bind("empty", cipher.encrypt("", context(organizationId, id))).bind("org", organizationId).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun insertQuote(quote: Quote) {
        db.sql(
            """INSERT INTO remittance_quote (id, org_id, beneficiary_id, direction, amount_cents, fee_cents, currency, rate, receive_amount, provider, expires_at, created_at)
               VALUES (:id, :org, :beneficiary, :direction, :amount, :fee, :currency, :rate, :receive, :provider, :expires, :at)""",
        ).bind("id", quote.id).bind("org", quote.organizationId).bind("beneficiary", quote.beneficiaryId).bind("direction", quote.direction.name).bind("amount", quote.amountCents)
            .bind("fee", quote.feeCents).bind("currency", quote.currency).bind("rate", quote.rate).bind("receive", quote.receiveAmount).bind("provider", quote.provider)
            .bind("expires", quote.expiresAt.utc()).bind("at", quote.createdAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun quote(organizationId: UUID, id: UUID): Quote? =
        db.sql("SELECT * FROM remittance_quote WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ ->
            Quote(
                r.uuid("id"), r.uuid("org_id"), r.uuid("beneficiary_id"), Direction.valueOf(r.text("direction")), r.long("amount_cents"), r.long("fee_cents"), r.text("currency"),
                r.get("rate", BigDecimal::class.java)!!, r.get("receive_amount", BigDecimal::class.java)!!, r.text("provider"), r.instant("expires_at"), r.instant("created_at"),
            )
        }.awaitOneOrNull()

    override suspend fun insertTransfer(transfer: Transfer): Boolean {
        val inserted = db.sql(
            """INSERT INTO remittance_transfer (id, org_id, quote_id, status, created_by, created_at, updated_at)
               VALUES (:id, :org, :quote, :status, :by, :at, :at) ON CONFLICT (quote_id) DO NOTHING""",
        ).bind("id", transfer.id).bind("org", transfer.organizationId).bind("quote", transfer.quoteId).bind("status", transfer.status.name).bind("by", transfer.createdBy)
            .bind("at", transfer.createdAt.utc()).fetch().awaitRowsUpdated() == 1L
        if (inserted) event(transfer.id, transfer.status, transfer.createdAt)
        return inserted
    }

    override suspend fun transfers(organizationId: UUID, limit: Int): List<Transfer> =
        db.sql("SELECT * FROM remittance_transfer WHERE org_id = :org ORDER BY created_at DESC LIMIT :limit").bind("org", organizationId).bind("limit", limit)
            .map { r, _ -> r.transfer() }.flow().toList()

    override suspend fun transfer(organizationId: UUID, id: UUID): Transfer? =
        db.sql("SELECT * FROM remittance_transfer WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.transfer() }.awaitOneOrNull()

    override suspend fun transferOfQuote(organizationId: UUID, quoteId: UUID): Transfer? =
        db.sql("SELECT * FROM remittance_transfer WHERE org_id = :org AND quote_id = :id").bind("org", organizationId).bind("id", quoteId).map { r, _ -> r.transfer() }.awaitOneOrNull()

    override suspend fun move(id: UUID, from: TransferStatus, to: TransferStatus, providerReference: String?, at: Instant): Boolean {
        val moved = db.sql("UPDATE remittance_transfer SET status = :to, provider_reference = :reference, updated_at = :at WHERE id = :id AND status = :from")
            .bind("to", to.name).bindOrNull("reference", providerReference).bind("at", at.utc()).bind("id", id).bind("from", from.name).fetch().awaitRowsUpdated() == 1L
        if (moved) event(id, to, at)
        return moved
    }

    override suspend fun events(transferId: UUID): List<TransferEvent> =
        db.sql("SELECT status, at FROM remittance_event WHERE transfer_id = :id ORDER BY at").bind("id", transferId)
            .map { r, _ -> TransferEvent(TransferStatus.valueOf(r.text("status")), r.instant("at")) }.flow().toList()

    private suspend fun event(id: UUID, status: TransferStatus, at: Instant) {
        db.sql("INSERT INTO remittance_event (transfer_id, status, at) VALUES (:id, :status, :at) ON CONFLICT DO NOTHING")
            .bind("id", id).bind("status", status.name).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    private fun Readable.beneficiary(): Beneficiary {
        val id = uuid("id")
        val context = context(uuid("org_id"), id)
        return Beneficiary(
            id, uuid("org_id"), text("name"), text("country"), PayoutMethod.valueOf(text("method")), cipher.decrypt(text("document"), context),
            textOrNull("account")?.let { cipher.decrypt(it, context) }, instant("created_at"),
        )
    }

    private fun Readable.transfer() = Transfer(
        uuid("id"), uuid("org_id"), uuid("quote_id"), TransferStatus.valueOf(text("status")), textOrNull("provider_reference"), text("created_by"), instant("created_at"), instant("updated_at"),
    )
}
