package org.stuvvion.stuvpayments.collections.api

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class IssuedCharge(val obligationId: UUID, val paymentUrl: String)
class ChargeOrder(val reference: String, val payerName: String, val payerEmail: String, val concept: String, val amountCents: Long, val vatPercent: BigDecimal)

/** [status]: PENDING, PAID, CANCELLED o REFUNDED. */
data class ReceivableBrief(
    val id: UUID, val reference: String, val payerName: String, val payerEmail: String, val concept: String, val amountCents: Long, val dueDate: LocalDate?, val status: String,
    val createdAt: Instant, val paymentUrl: String, val vatPercent: BigDecimal, val buyer: Buyer?,
)

class IncidentBrief(val kind: String, val detail: String, val createdAt: Instant, val resolved: Boolean, val receivable: ReceivableBrief?)

enum class ReceivableOrder { NEWEST, OLDEST_DUE, LARGEST }

/** Los campos null no filtran. Las fechas son días de Ecuador, ambos incluidos. */
data class ReceivableFilter(
    val status: String? = null, val minDaysOverdue: Int? = null, val dueFrom: LocalDate? = null, val dueTo: LocalDate? = null, val createdFrom: LocalDate? = null, val createdTo: LocalDate? = null,
    val paidFrom: LocalDate? = null, val paidTo: LocalDate? = null, val payer: String? = null, val minCents: Long? = null, val maxCents: Long? = null, val order: ReceivableOrder = ReceivableOrder.NEWEST,
)

/** [count] y [totalCents] son de todo lo que cumple el filtro, no solo de [items]. */
class ReceivableMatches(val count: Long, val totalCents: Long, val items: List<ReceivableBrief>)

/** Lo que puede ver quien tiene el enlace de un cobro. [privacyUrl]: aviso de privacidad de la organización, o vacío. */
class PublicCharge(val organizationId: UUID, val obligationId: UUID, val merchant: String, val concept: String, val reference: String, val privacyUrl: String)

/** Lo que otros módulos pueden pedir a los cobros. */
interface ReceivablesApi {
    /** Crea un cobro. Repetir la misma clave con los mismos datos devuelve el ya creado. */
    suspend fun issue(organizationId: UUID, idempotencyKey: String, order: ChargeOrder): IssuedCharge
    /** Cambia los datos para la factura. @throws org.stuvvion.stuvpayments.shared.domain.InvalidInputException */
    suspend fun setBuyer(organizationId: UUID, obligationId: UUID, buyer: Buyer)
    suspend fun brief(organizationId: UUID, obligationId: UUID): ReceivableBrief?
    /** null si el enlace no existe. */
    suspend fun publicCharge(token: String): PublicCharge?
    /** Nombre con el que cobra la organización, o vacío. */
    suspend fun merchant(organizationId: UUID): String
    suspend fun incident(organizationId: UUID, incidentId: UUID): IncidentBrief?
    /** Pendientes que vencen ese día, por id. [after]: último id recibido. */
    suspend fun pendingDueOn(organizationId: UUID, date: LocalDate, after: UUID?, limit: Int): List<ReceivableBrief>
    suspend fun search(organizationId: UUID, filter: ReceivableFilter, limit: Int): ReceivableMatches
}

/** Pago que saldó un cobro, o su devolución. [at]: cuándo se pagó o se devolvió. [channel]: CARD, CASH, TRANSFER u OTHER. [providerTx]: solo CARD es de Nuvei. [authorizationCode]: del banco o, en caja, el número de recibo. */
class PaidReceivable(
    val organizationId: UUID, val obligationId: UUID, val paymentId: UUID, val reference: String, val payerName: String, val amountCents: Long, val channel: String, val at: Instant,
    val providerTx: String, val authorizationCode: String?,
)

/** Se llama dentro de la transacción que registra el pago: si falla, el pago tampoco se registra y Nuvei reintenta el aviso. */
interface ReceivableListener {
    suspend fun paid(payment: PaidReceivable)
    suspend fun refunded(payment: PaidReceivable)
}
