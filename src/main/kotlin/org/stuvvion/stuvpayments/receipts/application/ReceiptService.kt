package org.stuvvion.stuvpayments.receipts.application

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import org.stuvvion.stuvpayments.collections.api.PaidReceivable
import org.stuvvion.stuvpayments.collections.api.ReceivableBrief
import org.stuvvion.stuvpayments.collections.api.ReceivableListener
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.shared.application.Mail
import org.stuvvion.stuvpayments.shared.application.MailSender
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.Money
import org.stuvvion.stuvpayments.shared.domain.ProviderException

/** [at]: cuándo se pagó o se devolvió. [attempts]: los ya hechos. */
class Receipt(
    val id: UUID, val organizationId: UUID, val obligationId: UUID, val paymentId: UUID, val refund: Boolean, val amountCents: Long, val channel: String, val providerTx: String?, val authorizationCode: String?,
    val at: Instant, val attempts: Int = 0,
)

interface ReceiptRepository {
    /** No hace nada si ese pago ya tiene el suyo. */
    suspend fun insert(r: Receipt, at: Instant)
    /** Toma el siguiente que toca y lo aparta hasta [until], para que otro servidor no lo envíe a la vez. */
    suspend fun claimDue(now: Instant, until: Instant): Receipt?
    suspend fun sent(id: UUID, at: Instant)
    /** [next] null: se abandona. */
    suspend fun failed(id: UUID, next: Instant?)
    suspend fun abandoned(organizationId: UUID, limit: Int): List<Receipt>
    /** false si no existe o no está abandonado. */
    suspend fun retry(organizationId: UUID, id: UUID, at: Instant): Boolean
}

/** Anota la confirmación de cada pago y devolución. Sin correo configurado no se anota: no deben salir confirmaciones viejas al configurarlo. */
class ReceiptQueue(private val repo: ReceiptRepository, private val mail: MailSender, private val clock: Clock) : ReceivableListener {
    override suspend fun paid(payment: PaidReceivable) = insert(payment, false)
    override suspend fun refunded(payment: PaidReceivable) = insert(payment, true)

    private suspend fun insert(p: PaidReceivable, refund: Boolean) {
        if (mail.configured) repo.insert(Receipt(UUID.randomUUID(), p.organizationId, p.obligationId, p.paymentId, refund, p.amountCents, p.channel, p.providerTx, p.authorizationCode, p.at), clock.instant().truncatedTo(ChronoUnit.MICROS))
    }
}

/** Nuvei exige confirmar cada pago por correo, con el detalle, la transacción y la autorización. */
class ReceiptService(
    private val repo: ReceiptRepository, private val receivables: ReceivablesApi, private val mail: MailSender, private val clock: Clock,
    /** Resend limita las peticiones por segundo de toda la cuenta. */
    private val pause: Duration = Duration.ofMillis(600),
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    /** Los abandonados, con su cobro. Omite los de quien pidió eliminar sus datos: ya no hay a quién escribir. */
    suspend fun failed(organizationId: UUID): List<Pair<Receipt, ReceivableBrief>> =
        repo.abandoned(organizationId, MAX_LISTED).mapNotNull { r -> receivables.brief(organizationId, r.obligationId)?.takeIf { it.payerEmail.isNotEmpty() }?.let { r to it } }

    /** Vuelve a la cola con todos sus intentos. */
    suspend fun retry(organizationId: UUID, id: UUID) {
        if (!mail.configured) throw ConflictException("email is not configured")
        if (!repo.retry(organizationId, id, now())) throw ConflictException("this receipt cannot be sent again")
    }

    suspend fun processDue() {
        if (!mail.configured) return
        repeat(MAX_PER_RUN) {
            val r = now().let { repo.claimDue(it, it.plus(LEASE)) } ?: return
            try {
                val o = receivables.brief(r.organizationId, r.obligationId)
                // Sin correo: la persona pidió eliminar sus datos.
                if (o == null || o.payerEmail.isEmpty()) repo.failed(r.id, null) else { mail.send(r.id, message(r, o, receivables.merchant(r.organizationId))); repo.sent(r.id, now()) }
            } catch (_: ProviderException) {
                val wait = WAITS.getOrNull(r.attempts)
                if (wait == null) log.error("receipt {} abandoned", r.id)
                repo.failed(r.id, wait?.let { now().plus(it) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("receipt {} failed: {}", r.id, e.javaClass.simpleName)
            }
            delay(pause.toMillis())
        }
    }

    private fun message(r: Receipt, o: ReceivableBrief, merchant: String): Mail {
        val card = r.channel == "CARD"
        val details = listOfNotNull(
            "Concepto" to o.concept, "Referencia" to o.reference, "Valor" to "US$ ${Money.decimal(r.amountCents).toPlainString()}", "Fecha" to EcuadorTime.local(r.at).format(DATE),
            "Medio" to when (r.channel) { "CARD" -> "Tarjeta"; "CASH" -> "Efectivo"; "TRANSFER" -> "Transferencia"; else -> "Otro medio" },
            r.providerTx?.takeIf { card }?.let { "Transacción" to it }, r.authorizationCode?.let { (if (card) "Autorización" else "Recibo") to it },
        ).joinToString("\n") { (k, v) -> "$k: $v" }
        val intro = when {
            !r.refund -> "Recibimos tu pago."
            card -> "Se devolvió tu pago a la tarjeta con la que lo hiciste. Tu banco puede tardar unos días en mostrarlo."
            else -> "Se registró la devolución de tu pago."
        }
        return Mail(merchant, null, o.payerEmail, (if (r.refund) "Devolución de tu pago a " else "Confirmación de tu pago a ") + merchant,
            "Hola ${o.payerName}:\n\n$intro\n\n$details\n\nSi algo no es correcto, preséntalo aquí: ${o.paymentUrl}\n\n$merchant\n\nEste correo no es una factura.")
    }

    private companion object {
        val LEASE: Duration = Duration.ofMinutes(2)
        val WAITS: List<Duration> = listOf(1L, 5L, 30L, 120L, 720L).map(Duration::ofMinutes)
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
        const val MAX_PER_RUN = 200
        const val MAX_LISTED = 100
    }
}
