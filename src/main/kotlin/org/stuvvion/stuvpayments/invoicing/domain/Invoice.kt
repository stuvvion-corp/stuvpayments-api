package org.stuvvion.stuvpayments.invoicing.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class InvoicingSettings(val organizationId: UUID, val enabled: Boolean, val emissionPointId: UUID, val emissionPoint: String, val updatedBy: String, val updatedAt: Instant)

enum class InvoiceStatus {
    PENDING,
    /** Falta la identificación de quien recibe la factura. */ NEEDS_DATA,
    /** Emitida; falta la autorización del SRI. */ SENT,
    AUTHORIZED,
    REJECTED,
    /** El pago se devolvió antes de emitirla. */ CANCELLED,
}

/** Factura de un pago. [request]: solicitud enviada, o null si no se envió ninguna que pueda haber llegado. [totalCents]: total de la factura. */
data class Invoice(
    val paymentId: UUID, val organizationId: UUID, val obligationId: UUID, val reference: String, val payerName: String, val amountCents: Long, val channel: String, val createdAt: Instant,
    val status: InvoiceStatus = InvoiceStatus.PENDING, val request: String? = null, val revision: Int = 0, val totalCents: Long? = null, val externalId: UUID? = null, val accessKey: String? = null,
    val authorizationNumber: String? = null, val authorizedAt: Instant? = null, val lastError: String? = null, val attempts: Int = 0, val nextAttemptAt: Instant? = createdAt,
    val refundedAt: Instant? = null, val creditNote: String? = null,
) {
    val idempotencyKey get() = "stuvpayments-$paymentId-$revision"
    val needsCreditNote get() = status == InvoiceStatus.AUTHORIZED && refundedAt != null && creditNote == null

    fun later(error: String?, now: Instant) = copy(lastError = error?.take(MAX_ERROR), attempts = attempts + 1, nextAttemptAt = now.plus(WAITS[attempts.coerceIn(WAITS.indices)]))
    /** Sale de la cola hasta que alguien intervenga. */
    fun stop(status: InvoiceStatus, error: String? = null) = copy(status = status, lastError = error?.take(MAX_ERROR), nextAttemptAt = null)

    private companion object {
        val WAITS: List<Duration> = listOf(1L, 1L, 2L, 5L, 15L, 60L).map(Duration::ofMinutes)
        const val MAX_ERROR = 500
    }
}

/**
 * Base e IVA de un importe que ya incluye el IVA. Con dos decimales no todo total es base + IVA (p. ej. 80,00 al 15 %):
 * en ese caso [totalCents] es el mayor posible sin superar lo cobrado, un centavo menos. Mismo criterio que Management.
 */
data class TaxBreakdown(val netCents: Long, val taxCents: Long) {
    val totalCents get() = netCents + taxCents

    companion object {
        fun ofGross(grossCents: Long, vatPercent: BigDecimal): TaxBreakdown {
            val rate = vatPercent.movePointLeft(2)
            var net = BigDecimal(grossCents).divide(BigDecimal.ONE + rate, 0, RoundingMode.CEILING).toLong()
            while (true) {
                val tax = BigDecimal(net).multiply(rate).setScale(0, RoundingMode.HALF_UP).toLong()
                if (net + tax <= grossCents) return TaxBreakdown(net, tax)
                net--
            }
        }
    }
}
