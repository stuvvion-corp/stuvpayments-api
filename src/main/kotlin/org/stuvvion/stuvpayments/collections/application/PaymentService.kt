package org.stuvvion.stuvpayments.collections.application

import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.accounts.api.NuveiAccountsApi
import org.stuvvion.stuvpayments.collections.api.ReceivableListener
import org.stuvvion.stuvpayments.collections.api.SettlementApi
import org.stuvvion.stuvpayments.collections.api.SettlementResult
import org.stuvvion.stuvpayments.collections.domain.IncidentKind
import org.stuvvion.stuvpayments.collections.domain.ObligationStatus
import org.stuvvion.stuvpayments.collections.domain.Payment
import org.stuvvion.stuvpayments.collections.domain.PaymentStatus
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice.Meaning
import org.stuvvion.stuvpayments.ledger.api.EntryKind
import org.stuvvion.stuvpayments.ledger.api.LedgerAccount
import org.stuvvion.stuvpayments.ledger.api.LedgerApi
import org.stuvvion.stuvpayments.ledger.api.Posting
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.Money

class PaymentService(
    private val repo: CollectionRepository, private val accounts: NuveiAccountsApi, private val verifier: NoticeVerifier, private val ledger: LedgerApi,
    private val tx: TransactionRunner, private val clock: Clock, private val listener: ReceivableListener,
) : SettlementApi {

    /** false si el aviso no es auténtico. Repetir un aviso no tiene efecto. Todo se guarda en una transacción o no se guarda nada. */
    suspend fun receive(accountId: UUID, body: String): Boolean {
        val credentials = accounts.byId(accountId) ?: return false
        val notice = verifier.verify(credentials, body) ?: return false
        val org = credentials.organizationId
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        tx.inTransaction {
            repo.lockTransaction(org, notice.providerTx)
            when (notice.meaning) {
                Meaning.APPROVED -> approve(org, notice, now)
                Meaning.REVERSED -> reverse(org, notice, now)
                Meaning.PARTIAL_REFUND -> review(org, IncidentKind.PARTIAL_REFUND, notice, "partial refund made outside STUV COLLECT", now)
                Meaning.DISPUTE -> review(org, IncidentKind.DISPUTE, notice, "payment in dispute", now)
                Meaning.OTHER -> Unit
            }
            repo.insertNotice(org, notice, now)
        }
        return true
    }

    private suspend fun approve(org: UUID, notice: ProviderNotice, now: Instant) {
        if (repo.paymentByTx(org, notice.providerTx) != null) return
        // Los avisos pueden llegar desordenados: si ya se anuló, esa transacción no paga nada.
        if (repo.wasReversed(org, notice.providerTx)) return
        // La cuenta de Nuvei puede cobrar también desde otros sistemas del cliente: lo que no es nuestro se ignora.
        val link = notice.devReference?.let { runCatching { UUID.fromString(it) }.getOrNull() }?.let { repo.link(org, it) } ?: return
        val o = repo.lockObligation(link.obligationId)!!
        if (notice.amountCents != o.amountCents) {
            val paid = notice.amountCents?.let { Money.decimal(it).toPlainString() } ?: "unknown"
            return repo.openIncident(org, IncidentKind.AMOUNT_MISMATCH, notice.providerTx, o.id, "expected ${Money.decimal(o.amountCents).toPlainString()}, approved $paid", now)
        }
        val excess = o.status != ObligationStatus.PENDING
        val payment = Payment(UUID.randomUUID(), org, o.id, link.id, notice.providerTx, notice.authorizationCode, o.amountCents, excess, PaymentStatus.APPROVED, now, null, null, null)
        repo.insertPayment(payment)
        repo.closeLink(link.id)
        ledger.post(org, EntryKind.PAYMENT_APPROVED, payment.id, now, listOf(
            Posting(LedgerAccount.PROVIDER_RECEIVABLE, payment.amountCents),
            Posting(if (excess) LedgerAccount.PAYER_CREDIT else LedgerAccount.PAYER_RECEIVABLE, -payment.amountCents),
        ))
        if (excess) repo.openIncident(org, IncidentKind.EXCESS_PAYMENT, notice.providerTx, o.id, "obligation was already ${o.status.name.lowercase()}: refund this payment", now)
        else { repo.setStatus(o.id, ObligationStatus.PAID, now); listener.paid(o.id, now) }
    }

    private suspend fun reverse(org: UUID, notice: ProviderNotice, now: Instant) {
        val seen = repo.paymentByTx(org, notice.providerTx) ?: return
        repo.lockObligation(seen.obligationId)
        if (seen.status == PaymentStatus.REVERSED) return
        repo.reversePayment(seen.id, now)
        ledger.post(org, EntryKind.PAYMENT_REVERSED, seen.id, now, listOf(
            Posting(if (seen.excess) LedgerAccount.PAYER_CREDIT else LedgerAccount.REFUNDS, seen.amountCents),
            Posting(LedgerAccount.PROVIDER_RECEIVABLE, -seen.amountCents),
        ))
        if (!seen.excess) { repo.setStatus(seen.obligationId, ObligationStatus.REFUNDED, now); listener.refunded(seen.obligationId, now) }
    }

    private suspend fun review(org: UUID, kind: IncidentKind, notice: ProviderNotice, detail: String, now: Instant) {
        val payment = repo.paymentByTx(org, notice.providerTx) ?: return
        repo.openIncident(org, kind, notice.providerTx, payment.obligationId, detail, now)
    }

    override suspend fun settle(organizationId: UUID, providerTx: String, grossCents: Long, netCents: Long, at: Instant): SettlementResult {
        val p = repo.lockPaymentByTx(organizationId, providerTx) ?: return SettlementResult.UNKNOWN_PAYMENT
        if (p.settledAt != null) return SettlementResult.ALREADY_SETTLED
        if (p.status == PaymentStatus.REVERSED) {
            repo.openIncident(organizationId, IncidentKind.SETTLEMENT_OF_REVERSED, providerTx, p.obligationId, "settled after being reversed", at)
            return SettlementResult.PAYMENT_REVERSED
        }
        if (p.amountCents != grossCents) {
            repo.openIncident(organizationId, IncidentKind.SETTLEMENT_MISMATCH, providerTx, p.obligationId,
                "collected ${Money.decimal(p.amountCents).toPlainString()}, settled ${Money.decimal(grossCents).toPlainString()}", at)
            return SettlementResult.AMOUNT_MISMATCH
        }
        repo.settlePayment(p.id, netCents, at)
        ledger.post(organizationId, EntryKind.PAYMENT_SETTLED, p.id, at, listOf(
            Posting(LedgerAccount.CLIENT_BANK, netCents), Posting(LedgerAccount.PROVIDER_DEDUCTIONS, grossCents - netCents), Posting(LedgerAccount.PROVIDER_RECEIVABLE, -grossCents),
        ))
        return SettlementResult.MATCHED
    }
}
