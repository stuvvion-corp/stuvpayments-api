package org.stuvvion.stuvpayments.collections.application

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.accounts.api.GatewayAccountsApi
import org.stuvvion.stuvpayments.collections.api.PaidReceivable
import org.stuvvion.stuvpayments.collections.api.ReceivableListener
import org.stuvvion.stuvpayments.collections.api.SettlementApi
import org.stuvvion.stuvpayments.collections.api.SettlementResult
import org.stuvvion.stuvpayments.collections.domain.CollectionCalendar
import org.stuvvion.stuvpayments.collections.domain.IncidentKind
import org.stuvvion.stuvpayments.collections.domain.Obligation
import org.stuvvion.stuvpayments.collections.domain.ObligationStatus
import org.stuvvion.stuvpayments.collections.domain.Payment
import org.stuvvion.stuvpayments.collections.domain.PaymentChannel
import org.stuvvion.stuvpayments.collections.domain.PaymentStatus
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice.Meaning
import org.stuvvion.stuvpayments.ledger.api.EntryKind
import org.stuvvion.stuvpayments.ledger.api.LedgerAccount
import org.stuvvion.stuvpayments.ledger.api.LedgerApi
import org.stuvvion.stuvpayments.ledger.api.Posting
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.Money
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

class PaymentService(
    private val repo: CollectionRepository, private val accounts: GatewayAccountsApi, private val verifier: NoticeVerifier, private val ledger: LedgerApi,
    private val tx: TransactionRunner, private val clock: Clock, private val listeners: List<ReceivableListener>, private val refunds: RefundGateway,
) : SettlementApi {

    /** false si el aviso no es auténtico. Repetir un aviso no tiene efecto. Todo se guarda en una transacción o no se guarda nada. */
    suspend fun receive(accountId: UUID, body: String, provider: String = "nuvei", headers: Map<String, String> = emptyMap()): Boolean {
        val credentials = accounts.byId(accountId)?.takeIf { it.provider == provider } ?: return false
        val notice = verifier.verify(credentials, body, headers) ?: return false
        val org = credentials.organizationId
        val now = now()
        tx.inTransaction {
            repo.lockTransaction(org, notice.providerTx)
            when (notice.meaning) {
                Meaning.APPROVED -> approve(org, notice, now)
                Meaning.REVERSED -> reverse(org, notice.providerTx, now)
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
        val payment = Payment(UUID.randomUUID(), org, o.id, link.id, notice.providerTx, notice.authorizationCode, o.amountCents, excess, PaymentStatus.APPROVED, now, null, null, null, day(org, now))
        repo.insertPayment(payment)
        repo.closeLink(link.id)
        ledger.post(org, EntryKind.PAYMENT_APPROVED, payment.id, now, listOf(
            Posting(LedgerAccount.PROVIDER_RECEIVABLE, payment.amountCents),
            Posting(if (excess) LedgerAccount.PAYER_CREDIT else LedgerAccount.PAYER_RECEIVABLE, -payment.amountCents),
        ))
        if (excess) repo.openIncident(org, IncidentKind.EXCESS_PAYMENT, notice.providerTx, o.id, "obligation was already ${o.status.name.lowercase()}: refund this payment", now)
        else { repo.setStatus(o.id, ObligationStatus.PAID, now); announce(o, payment) }
    }

    /** Quien llama ya bloqueó la transacción con [CollectionRepository.lockTransaction]. */
    private suspend fun reverse(org: UUID, providerTx: String, now: Instant) {
        val seen = repo.paymentByTx(org, providerTx) ?: return
        val o = repo.lockObligation(seen.obligationId)!!
        if (seen.status == PaymentStatus.REVERSED) return
        repo.reversePayment(seen.id, now, day(org, now))
        ledger.post(org, EntryKind.PAYMENT_REVERSED, seen.id, now, listOf(
            Posting(if (seen.excess) LedgerAccount.PAYER_CREDIT else LedgerAccount.REFUNDS, seen.amountCents),
            Posting(if (seen.channel == PaymentChannel.CARD) LedgerAccount.PROVIDER_RECEIVABLE else LedgerAccount.CLIENT_DIRECT, -seen.amountCents),
        ))
        if (!seen.excess) {
            repo.setStatus(seen.obligationId, ObligationStatus.REFUNDED, now)
            val refunded = event(o, seen, now)
            listeners.forEach { it.refunded(refunded) }
        }
    }

    /** Registra un cobro hecho fuera de Nuvei. Si alguien estaba pagando con tarjeta a la vez, ese segundo pago queda como pago de más. */
    suspend fun recordDirect(org: UUID, obligationId: UUID, channel: PaymentChannel, amountCents: Long, receipt: String?, by: String): Payment {
        if (channel == PaymentChannel.CARD) throw InvalidInputException("card payments are recorded by the payment gateway")
        val number = receipt?.trim()?.ifEmpty { null }
        if (number != null && (number.length > 50 || number.any { it.isISOControl() })) throw InvalidInputException("receipt must have at most 50 characters")
        return tx.inTransaction {
            repo.obligation(org, obligationId) ?: throw NotFoundException("obligation")
            val o = repo.lockObligation(obligationId)!!
            if (o.status != ObligationStatus.PENDING) throw ConflictException("obligation is not pending")
            if (amountCents != o.amountCents) throw InvalidInputException("amountCents must match the obligation")
            val now = now()
            val id = UUID.randomUUID()
            val payment = Payment(id, org, o.id, null, "DIR-$id", number, o.amountCents, false, PaymentStatus.APPROVED, now, null, now, o.amountCents, day(org, now), channel, by)
            repo.insertPayment(payment)
            repo.openLink(o.id)?.let { repo.closeLink(it.id) }
            ledger.post(org, EntryKind.PAYMENT_APPROVED, id, now, listOf(Posting(LedgerAccount.CLIENT_DIRECT, o.amountCents), Posting(LedgerAccount.PAYER_RECEIVABLE, -o.amountCents)))
            repo.setStatus(o.id, ObligationStatus.PAID, now)
            announce(o, payment)
            payment
        }
    }

    /**
     * Devuelve el pago completo. Con tarjeta se pide a Nuvei; si no responde de forma concluyente, el pago sigue aprobado hasta que llegue su aviso.
     * Un pago registrado a mano solo se anota como devuelto: el dinero lo entrega el cliente.
     */
    suspend fun refund(org: UUID, paymentId: UUID): Payment {
        val p = tx.inTransaction {
            val found = lockedPayment(org, paymentId)
            val now = now()
            if (found.status == PaymentStatus.REVERSED) throw ConflictException("payment is already refunded")
            if (found.channel != PaymentChannel.CARD) reverse(org, found.providerTx, now)
            else {
                if (found.refundRequestedAt?.isAfter(now.minus(REFUND_WAIT)) == true) throw ConflictException("a refund is already in progress")
                repo.setRefundRequested(found.id, now)
            }
            found
        }
        if (p.channel == PaymentChannel.CARD) {
            // Devuelve la pasarela que cobró, aunque después se haya cambiado a otra.
            val credentials = p.linkId?.let { repo.link(org, it)?.accountId }?.let { accounts.byId(it) } ?: accounts.active(org)
            when (credentials?.let { refunds.refund(it, p.providerTx) }) {
                RefundOutcome.DONE -> tx.inTransaction { repo.lockTransaction(org, p.providerTx); reverse(org, p.providerTx, now()) }
                RefundOutcome.PENDING -> Unit
                RefundOutcome.REJECTED -> { repo.setRefundRequested(p.id, null); throw ConflictException("the payment gateway rejected the refund") }
                null -> { repo.setRefundRequested(p.id, null); throw ConflictException("card payments are not enabled") }
            }
        }
        return repo.payment(org, paymentId)!!
    }

    private suspend fun lockedPayment(org: UUID, id: UUID): Payment {
        val found = repo.payment(org, id) ?: throw NotFoundException("payment")
        repo.lockTransaction(org, found.providerTx)
        return repo.payment(org, id)!!
    }

    private suspend fun announce(o: Obligation, p: Payment) {
        val paid = event(o, p, p.approvedAt)
        listeners.forEach { it.paid(paid) }
    }

    private fun event(o: Obligation, p: Payment, at: Instant) = PaidReceivable(o.organizationId, o.id, p.id, o.reference, o.payerName, p.amountCents, p.channel.name, at, p.providerTx, p.authorizationCode)

    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)
    private suspend fun day(org: UUID, at: Instant) = (repo.calendar(org) ?: CollectionCalendar()).dayOf(at)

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

    private companion object {
        /** Pasado este tiempo sin respuesta ni aviso se puede volver a pedir: Nuvei no devuelve dos veces el total de una transacción ya devuelta. */
        val REFUND_WAIT: Duration = Duration.ofMinutes(10)
    }
}
