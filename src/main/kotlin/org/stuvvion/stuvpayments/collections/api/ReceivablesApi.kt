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
    val createdAt: Instant, val paymentUrl: String,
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

/** Lo que otros módulos pueden pedir a los cobros. */
interface ReceivablesApi {
    /** Crea un cobro. Repetir la misma clave con los mismos datos devuelve el ya creado. */
    suspend fun issue(organizationId: UUID, idempotencyKey: String, order: ChargeOrder): IssuedCharge
    suspend fun brief(organizationId: UUID, obligationId: UUID): ReceivableBrief?
    suspend fun incident(organizationId: UUID, incidentId: UUID): IncidentBrief?
    /** Pendientes que vencen ese día, por id. [after]: último id recibido. */
    suspend fun pendingDueOn(organizationId: UUID, date: LocalDate, after: UUID?, limit: Int): List<ReceivableBrief>
    suspend fun search(organizationId: UUID, filter: ReceivableFilter, limit: Int): ReceivableMatches
}

/** Se llama dentro de la transacción que registra el pago: si falla, el pago tampoco se registra y Nuvei reintenta el aviso. */
interface ReceivableListener {
    suspend fun paid(obligationId: UUID, at: Instant)
    suspend fun refunded(obligationId: UUID, at: Instant)
}
