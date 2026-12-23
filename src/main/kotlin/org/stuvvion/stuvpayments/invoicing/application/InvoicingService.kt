package org.stuvvion.stuvpayments.invoicing.application

import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.collections.api.PaidReceivable
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.collections.api.ReceivableListener
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.invoicing.domain.Invoice
import org.stuvvion.stuvpayments.invoicing.domain.InvoiceStatus
import org.stuvvion.stuvpayments.invoicing.domain.InvoicingSettings
import org.stuvvion.stuvpayments.invoicing.domain.TaxBreakdown
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

/** Anota en la cola la factura de cada pago. No depende de los cobros, que lo llaman a él. */
class InvoiceQueue(private val repo: InvoiceRepository, private val issuer: InvoiceIssuer) : ReceivableListener, PersonalDataHolder {
    override suspend fun paid(payment: PaidReceivable) {
        if (!issuer.configured || repo.settings(payment.organizationId)?.enabled != true) return
        repo.insert(Invoice(payment.paymentId, payment.organizationId, payment.obligationId, payment.reference, payment.payerName, payment.amountCents, payment.channel, payment.at))
    }

    override suspend fun refunded(payment: PaidReceivable) = repo.refunded(payment.obligationId, payment.at)
    override suspend fun erase(obligationId: UUID, complete: Boolean) = repo.erase(obligationId, complete)
}

/** Factura electrónica de cada pago, a nombre de la organización que cobra. */
class InvoicingService(private val repo: InvoiceRepository, private val receivables: ReceivablesApi, private val issuer: InvoiceIssuer, private val tx: TransactionRunner, private val clock: Clock) {
    private val log = LoggerFactory.getLogger(javaClass)
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)
    val available get() = issuer.configured

    suspend fun settings(organizationId: UUID): InvoicingSettings? = repo.settings(organizationId)
    suspend fun emissionPoints(organizationId: UUID): List<EmissionPoint> { requireAvailable(); return issuer.emissionPoints(organizationId) }

    /** Vale para los pagos que se confirmen desde ahora. */
    suspend fun save(organizationId: UUID, enabled: Boolean, emissionPointId: UUID, by: String): InvoicingSettings {
        val current = repo.settings(organizationId)
        // Apagarla no depende de que Facturación responda.
        val label = if (!enabled && current?.emissionPointId == emissionPointId) current.emissionPoint else {
            val point = emissionPoints(organizationId).find { it.id == emissionPointId } ?: throw InvalidInputException("unknown emission point")
            if (enabled && !point.hasCertificate) throw ConflictException("the issuer has no valid certificate")
            point.label
        }
        return InvoicingSettings(organizationId, enabled, emissionPointId, label, by, now()).also { repo.save(it) }
    }

    suspend fun invoice(organizationId: UUID, obligationId: UUID): Invoice? = repo.byObligation(organizationId, obligationId)
    suspend fun attention(organizationId: UUID, limit: Int): List<Invoice> = repo.attention(organizationId, limit.coerceIn(1, 200))

    /** Guarda los datos de quien recibe la factura. Si estaba detenida por falta de datos o rechazada, vuelve a la cola. */
    suspend fun setBuyer(organizationId: UUID, obligationId: UUID, buyer: Buyer) = tx.inTransaction {
        repo.byObligation(organizationId, obligationId)
        val i = repo.lock(obligationId)?.takeIf { it.organizationId == organizationId }
        val stopped = i?.status == InvoiceStatus.NEEDS_DATA || i?.status == InvoiceStatus.REJECTED
        if (i != null && (i.refundedAt != null || !stopped && (i.status != InvoiceStatus.PENDING || i.request != null))) throw ConflictException("the invoice can no longer be changed")
        receivables.setBuyer(organizationId, obligationId, buyer)
        if (i != null && stopped) {
            val now = now()
            val revision = if (i.status == InvoiceStatus.REJECTED) i.revision + 1 else i.revision
            repo.update(i.copy(status = InvoiceStatus.PENDING, request = null, revision = revision, totalCents = null, externalId = null, accessKey = null, lastError = null, attempts = 0, nextAttemptAt = now), now)
        }
    }

    suspend fun pdf(organizationId: UUID, obligationId: UUID): ByteArray {
        val i = repo.byObligation(organizationId, obligationId) ?: throw NotFoundException("invoice")
        return issuer.pdf(organizationId, i.externalId ?: throw ConflictException("the invoice is not issued yet"))
    }

    /** La nota de crédito se emite en Facturación; aquí se anota su número. */
    suspend fun recordCreditNote(organizationId: UUID, obligationId: UUID, number: String) {
        val clean = number.trim()
        if (clean.length !in 3..60 || clean.any { it.isISOControl() }) throw InvalidInputException("number must have 3-60 characters")
        val i = repo.byObligation(organizationId, obligationId) ?: throw NotFoundException("invoice")
        if (!i.needsCreditNote) throw ConflictException("the invoice does not need a credit note")
        repo.setCreditNote(i.paymentId, clean, now())
    }

    /** Envía y consulta lo que toca. Se puede llamar desde varios servidores a la vez. */
    suspend fun processDue() {
        if (!issuer.configured) return
        repeat(MAX_PER_RUN) {
            val i = now().let { repo.claimDue(it, it.plus(LEASE)) } ?: return
            try {
                if (i.status == InvoiceStatus.SENT) apply(i, issuer.status(i.organizationId, i.externalId!!)) else send(i)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Una factura con problemas no detiene a las demás: se vuelve a intentar al acabar su turno.
                log.error("invoice of payment {} failed: {}", i.paymentId, e.javaClass.simpleName)
            }
        }
    }

    private suspend fun send(claimed: Invoice) {
        val ready = if (claimed.request != null) claimed else prepare(claimed) ?: return
        val reply = issuer.issue(ready.organizationId, ready.idempotencyKey, ready.request!!)
        // Un rechazo al primer envío, o uno que Facturación da después de buscar la clave, asegura que no la emitió: la próxima vez se arma con los datos de ese momento.
        val notIssued = reply is IssueReply.Refused && (claimed.request == null || reply.httpStatus in setOf(404, 409))
        apply(if (notIssued) ready.copy(request = null) else ready, reply)
    }

    /** Arma la solicitud y la guarda antes de enviarla. null: no hay nada que enviar. */
    private suspend fun prepare(claimed: Invoice): Invoice? = tx.inTransaction {
        val i = repo.lock(claimed.obligationId)!!
        val now = now()
        val settings = repo.settings(i.organizationId)!!
        val o = receivables.brief(i.organizationId, i.obligationId)!!
        val amount = TaxBreakdown.ofGross(i.amountCents, o.vatPercent)
        val next = when {
            i.refundedAt != null -> i.stop(InvoiceStatus.CANCELLED)
            !settings.enabled -> i.later("invoicing_disabled", now)
            o.buyer == null && i.amountCents >= FINAL_CONSUMER_LIMIT_CENTS -> i.stop(InvoiceStatus.NEEDS_DATA)
            else -> issuer.request(
                InvoiceDraft(settings.emissionPointId, EcuadorTime.local(now).toLocalDate(), o.buyer, o.payerEmail, o.reference, o.concept, amount, o.vatPercent, i.channel),
            )?.let { i.copy(request = it, totalCents = amount.totalCents) } ?: i.stop(InvoiceStatus.REJECTED, "unsupported VAT percent")
        }
        repo.update(next, now)
        next.takeIf { it.request != null }
    }

    private suspend fun apply(i: Invoice, reply: IssueReply) {
        val now = now()
        val next = when (reply) {
            is IssueReply.Unavailable -> i.later(reply.error, now)
            is IssueReply.Refused -> if (i.status == InvoiceStatus.PENDING && reply.httpStatus in setOf(400, 422)) i.stop(InvoiceStatus.REJECTED, reply.error) else i.later(reply.error, now)
            is IssueReply.Issued -> {
                val known = i.copy(externalId = reply.id, accessKey = reply.accessKey ?: i.accessKey, authorizationNumber = reply.authorizationNumber, authorizedAt = reply.authorizedAt)
                when (reply.outcome) {
                    IssueReply.Outcome.AUTHORIZED -> known.stop(InvoiceStatus.AUTHORIZED)
                    IssueReply.Outcome.REJECTED -> known.stop(InvoiceStatus.REJECTED, reply.error ?: "rejected")
                    IssueReply.Outcome.IN_PROGRESS -> known.copy(status = InvoiceStatus.SENT, attempts = if (i.status == InvoiceStatus.SENT) i.attempts else 0).later(null, now)
                }
            }
        }
        repo.update(next, now)
    }

    private fun requireAvailable() { if (!issuer.configured) throw ConflictException("electronic invoicing is not configured") }

    private companion object {
        /** Desde este importe la factura debe identificar al adquirente (Decreto Ejecutivo 586, Registro Oficial 186 de 10 de noviembre de 2022). */
        const val FINAL_CONSUMER_LIMIT_CENTS = 5_000L
        /** Más que lo que puede tardar un envío. */
        val LEASE: Duration = Duration.ofMinutes(2)
        const val MAX_PER_RUN = 500
    }
}
