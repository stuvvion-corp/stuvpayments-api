package org.stuvvion.stuvpayments.collections.domain

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.Buyer

enum class ObligationStatus { PENDING, PAID, CANCELLED, REFUNDED }

/** Lo que un pagador debe al cliente. [publicToken] identifica su página de pago y no se puede adivinar. */
data class Obligation(
    val id: UUID, val organizationId: UUID, val reference: String, val publicToken: String, val payerName: String, val payerEmail: String, val concept: String,
    /** Total, con IVA incluido. */
    val amountCents: Long, val vatPercent: BigDecimal, val dueDate: LocalDate?, val status: ObligationStatus, val createdAt: Instant, val updatedAt: Instant,
    val buyer: Buyer? = null,
    /** A dónde vuelve quien paga (tienda en línea). Solo se muestra como enlace. */
    val returnUrl: String? = null,
)

/** Enlace pedido a Nuvei. [url] es null mientras se crea. Un enlace cerrado todavía puede traer un pago que se hizo antes de cerrarlo. */
data class PaymentLink(val id: UUID, val organizationId: UUID, val obligationId: UUID, val url: String?, val open: Boolean, val createdAt: Instant, val expiresAt: Instant, val accountId: UUID? = null)

enum class PaymentStatus { APPROVED, REVERSED }

/** CARD pasa por Nuvei. Los demás los cobra el cliente por su cuenta y aquí solo se registran. */
enum class PaymentChannel { CARD, CASH, TRANSFER, OTHER }

/** Pago aprobado por Nuvei o registrado por el cliente. [businessDate]: día contable. [recordedBy]: quién lo registró, si no fue Nuvei. [excess]: no cubre una obligación pendiente y hay que devolverla. */
data class Payment(
    val id: UUID, val organizationId: UUID, val obligationId: UUID, val linkId: UUID?, val providerTx: String, val authorizationCode: String?, val amountCents: Long,
    val excess: Boolean, val status: PaymentStatus, val approvedAt: Instant, val reversedAt: Instant?, val settledAt: Instant?, val netCents: Long?,
    val businessDate: LocalDate, val channel: PaymentChannel = PaymentChannel.CARD, val recordedBy: String? = null, val refundRequestedAt: Instant? = null,
)

/** Totales para la pantalla de inicio, calculados en la base: la app no descarga las filas para sumarlas. */
data class CollectionSummary(val pendingCount: Long, val pendingCents: Long, val overdueCount: Long, val overdueCents: Long, val unsettledCount: Long, val unsettledCents: Long, val openIncidents: Long)

enum class IncidentKind {
    /** Nuvei aprobó un monto distinto al pedido. */ AMOUNT_MISMATCH,
    /** Pago sobre una obligación ya pagada, anulada o reembolsada. */ EXCESS_PAYMENT,
    /** Reembolso parcial hecho fuera de este sistema. */ PARTIAL_REFUND,
    /** El titular de la tarjeta desconoció el cobro. */ DISPUTE,
    /** El archivo de liquidación trae otro monto. */ SETTLEMENT_MISMATCH,
    /** Se abonó un pago que ya estaba reembolsado. */ SETTLEMENT_OF_REVERSED,
}

data class Incident(
    val id: UUID, val organizationId: UUID, val kind: IncidentKind, val providerTx: String, val obligationId: UUID?, val detail: String,
    val createdAt: Instant, val resolvedAt: Instant?, val resolvedBy: String?, val resolution: String?,
)

/** Aviso cuya firma ya se comprobó. */
data class ProviderNotice(val providerTx: String, val status: Int, val statusDetail: Int?, val devReference: String?, val amountCents: Long?, val authorizationCode: String?) {
    enum class Meaning { APPROVED, REVERSED, PARTIAL_REFUND, DISPUTE, OTHER }

    /** Códigos en developers.paymentez.com/api: "Status details". */
    val meaning: Meaning get() = when {
        statusDetail == 34 -> Meaning.PARTIAL_REFUND
        statusDetail == 4 -> Meaning.DISPUTE
        status == 1 && statusDetail == 3 -> Meaning.APPROVED
        status == 2 || statusDetail in REVERSED -> Meaning.REVERSED
        else -> Meaning.OTHER
    }

    companion object {
        private val REVERSED = setOf(7, 8, 29)

        /** Para las demás pasarelas: se guarda con los códigos de Nuvei equivalentes, que son los de la tabla de avisos. */
        fun of(meaning: Meaning, providerTx: String, devReference: String? = null, amountCents: Long? = null, authorizationCode: String? = null): ProviderNotice {
            val (status, detail) = when (meaning) {
                Meaning.APPROVED -> 1 to 3
                Meaning.REVERSED -> 2 to null
                Meaning.PARTIAL_REFUND -> 1 to 34
                Meaning.DISPUTE -> 1 to 4
                Meaning.OTHER -> 0 to null
            }
            return ProviderNotice(providerTx, status, detail, devReference, amountCents, authorizationCode)
        }
    }
}
