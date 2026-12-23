package org.stuvvion.stuvpayments.invoicing.application

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.invoicing.domain.Invoice
import org.stuvvion.stuvpayments.invoicing.domain.InvoicingSettings
import org.stuvvion.stuvpayments.invoicing.domain.TaxBreakdown

interface InvoiceRepository {
    suspend fun settings(organizationId: UUID): InvoicingSettings?
    suspend fun save(settings: InvoicingSettings)
    suspend fun insert(invoice: Invoice)
    suspend fun byObligation(organizationId: UUID, obligationId: UUID): Invoice?
    /** Bloquea la fila hasta el fin de la transacción. */
    suspend fun lock(obligationId: UUID): Invoice?
    /** Toma la siguiente que toca y la aparta hasta [until], para que otro servidor no la procese a la vez. */
    suspend fun claimDue(now: Instant, until: Instant): Invoice?
    /** No cambia la devolución ni la nota de crédito, ni una factura ya cancelada: las escriben otras operaciones a la vez. */
    suspend fun update(invoice: Invoice, at: Instant)
    /** Anota la devolución. Si aún no se había enviado, la cancela. */
    suspend fun refunded(obligationId: UUID, at: Instant)
    suspend fun setCreditNote(paymentId: UUID, number: String, at: Instant)
    /** Vacía la solicitud guardada, que lleva los datos del cliente, salvo si todavía se está emitiendo. Con [complete], también el nombre y la referencia. */
    suspend fun erase(obligationId: UUID, complete: Boolean)
    /** Las que necesitan que alguien haga algo, de la más reciente a la más antigua. */
    suspend fun attention(organizationId: UUID, limit: Int): List<Invoice>
}

/** [environment]: 1 pruebas, 2 producción. */
data class EmissionPoint(val id: UUID, val label: String, val environment: Int, val hasCertificate: Boolean)

/** [buyer] null: consumidor final. */
class InvoiceDraft(
    val emissionPointId: UUID, val issueDate: LocalDate, val buyer: Buyer?, val email: String, val reference: String, val description: String, val amount: TaxBreakdown, val vatPercent: BigDecimal,
    val channel: String,
)

sealed interface IssueReply {
    enum class Outcome { AUTHORIZED, REJECTED, IN_PROGRESS }
    class Issued(val id: UUID, val outcome: Outcome, val accessKey: String?, val authorizationNumber: String?, val authorizedAt: Instant?, val error: String?) : IssueReply
    class Refused(val httpStatus: Int, val error: String) : IssueReply
    /** No se sabe si llegó. */
    class Unavailable(val error: String) : IssueReply
}

/** STUVVION Facturación, que firma y envía al SRI. */
interface InvoiceIssuer {
    val configured: Boolean
    /** Solicitud lista para enviar, o null si Facturación no admite ese porcentaje de IVA. */
    fun request(draft: InvoiceDraft): String?
    suspend fun issue(organizationId: UUID, idempotencyKey: String, request: String): IssueReply
    suspend fun status(organizationId: UUID, id: UUID): IssueReply
    /** @throws org.stuvvion.stuvpayments.shared.domain.ConflictException si Facturación no responde o no lo permite. */
    suspend fun pdf(organizationId: UUID, id: UUID): ByteArray
    /** Los activos. Mismos errores que [pdf]. */
    suspend fun emissionPoints(organizationId: UUID): List<EmissionPoint>
}
