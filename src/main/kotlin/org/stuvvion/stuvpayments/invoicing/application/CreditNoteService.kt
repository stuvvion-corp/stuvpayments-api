package org.stuvvion.stuvpayments.invoicing.application

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.stuvvion.stuvpayments.invoicing.domain.AccessKey
import org.stuvvion.stuvpayments.invoicing.domain.CreditNote
import org.stuvvion.stuvpayments.invoicing.domain.CreditNoteStatus
import org.stuvvion.stuvpayments.invoicing.domain.Invoice
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

interface CreditNoteRepository {
    /** Anota en la cola la nota de cada factura autorizada cuyo pago se devolvió, en cualquier orden en que hayan ocurrido. */
    suspend fun enqueueMissing(now: Instant)
    suspend fun claimDue(now: Instant, until: Instant): CreditNote?
    suspend fun update(note: CreditNote, at: Instant)
    suspend fun byPayments(ids: Collection<UUID>): Map<UUID, CreditNote>
}

/** Nota de crédito electrónica de cada pago facturado y devuelto. Se emite aunque la organización haya apagado la facturación: corrige una factura que ya existe. */
class CreditNoteService(private val repo: CreditNoteRepository, private val invoices: InvoiceRepository, private val issuer: InvoiceIssuer, private val tx: TransactionRunner, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(javaClass)
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    suspend fun of(invoices: List<Invoice>): Map<UUID, CreditNote> = invoices.filter { it.refundedAt != null }.map { it.paymentId }.let { if (it.isEmpty()) emptyMap() else repo.byPayments(it) }

    suspend fun pdf(organizationId: UUID, obligationId: UUID): ByteArray {
        val i = invoices.byObligation(organizationId, obligationId) ?: throw NotFoundException("invoice")
        return issuer.pdf(organizationId, note(i)?.externalId ?: throw ConflictException("the credit note is not issued yet"))
    }

    /** Vuelve a emitir una rechazada, con otra clave: la anterior ya quedó registrada en Facturación. */
    suspend fun retry(organizationId: UUID, obligationId: UUID) = tx.inTransaction {
        val (_, note) = stopped(organizationId, obligationId)
        if (note.status != CreditNoteStatus.REJECTED) throw ConflictException("the invoice does not admit a credit note")
        now().let { repo.update(CreditNote(note.paymentId, organizationId, note.createdAt, revision = note.revision + 1, nextAttemptAt = it), it) }
    }

    /** Anota cómo se resolvió por fuera una que no se pudo emitir. */
    suspend fun record(organizationId: UUID, obligationId: UUID, number: String) {
        val clean = number.trim()
        if (clean.length !in 3..60 || clean.any { it.isISOControl() }) throw InvalidInputException("number must have 3-60 characters")
        tx.inTransaction { invoices.setCreditNote(stopped(organizationId, obligationId).first.paymentId, clean, now()) }
    }

    /** Se puede llamar desde varios servidores a la vez. */
    suspend fun processDue() {
        if (!issuer.configured) return
        repo.enqueueMissing(now())
        repeat(MAX_PER_RUN) {
            val note = now().let { repo.claimDue(it, it.plus(LEASE)) } ?: return
            try {
                if (note.status == CreditNoteStatus.SENT) apply(note, issuer.status(note.organizationId, note.externalId!!)) else send(note)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("credit note of payment {} failed: {}", note.paymentId, e.javaClass.simpleName)
            }
        }
    }

    private suspend fun send(claimed: CreditNote) {
        val ready = if (claimed.request != null) claimed else prepare(claimed) ?: return
        val reply = issuer.issueCreditNote(ready.organizationId, ready.idempotencyKey, ready.request!!)
        // Mismo criterio que con las facturas: estos rechazos aseguran que no se emitió.
        val notIssued = reply is IssueReply.Refused && (claimed.request == null || reply.httpStatus in setOf(404, 409))
        apply(if (notIssued) ready.copy(request = null) else ready, reply)
    }

    private suspend fun prepare(note: CreditNote): CreditNote? {
        val now = now()
        val i = invoices.byPayment(note.paymentId)!!
        val source = i.request
        val next = if (source == null) note.stop(CreditNoteStatus.REJECTED, "the invoice data was erased") else
            issuer.creditNoteRequest(source, AccessKey(i.accessKey!!), EcuadorTime.local(now).toLocalDate())?.let { note.copy(request = it) } ?: note.stop(CreditNoteStatus.NOT_ALLOWED)
        repo.update(next, now)
        return next.takeIf { it.request != null }
    }

    private suspend fun apply(n: CreditNote, reply: IssueReply) {
        val now = now()
        val next = when (reply) {
            is IssueReply.Unavailable -> n.later(reply.error, now)
            is IssueReply.Refused -> if (n.status == CreditNoteStatus.PENDING && reply.httpStatus in setOf(400, 422)) n.stop(CreditNoteStatus.REJECTED, reply.error) else n.later(reply.error, now)
            is IssueReply.Issued -> {
                val known = n.copy(externalId = reply.id, accessKey = reply.accessKey ?: n.accessKey, authorizationNumber = reply.authorizationNumber, authorizedAt = reply.authorizedAt)
                when (reply.outcome) {
                    IssueReply.Outcome.AUTHORIZED -> known.stop(CreditNoteStatus.AUTHORIZED)
                    IssueReply.Outcome.REJECTED -> known.stop(CreditNoteStatus.REJECTED, reply.error ?: "rejected")
                    IssueReply.Outcome.IN_PROGRESS -> known.copy(status = CreditNoteStatus.SENT, attempts = if (n.status == CreditNoteStatus.SENT) n.attempts else 0).later(null, now)
                }
            }
        }
        tx.inTransaction {
            repo.update(next, now)
            if (next.status == CreditNoteStatus.AUTHORIZED) invoices.setCreditNote(next.paymentId, AccessKey(next.accessKey!!).number, now)
        }
    }

    private suspend fun note(i: Invoice) = repo.byPayments(listOf(i.paymentId))[i.paymentId]

    /** Bloquea la factura, para que reintentar y anotar a mano no ocurran a la vez. */
    private suspend fun stopped(organizationId: UUID, obligationId: UUID): Pair<Invoice, CreditNote> {
        val i = invoices.lock(obligationId)?.takeIf { it.organizationId == organizationId } ?: throw NotFoundException("invoice")
        val note = note(i)?.takeIf { it.stopped && i.creditNote == null } ?: throw ConflictException("the invoice does not need a credit note")
        return i to note
    }

    private companion object {
        val LEASE: Duration = Duration.ofMinutes(2)
        const val MAX_PER_RUN = 500
    }
}
