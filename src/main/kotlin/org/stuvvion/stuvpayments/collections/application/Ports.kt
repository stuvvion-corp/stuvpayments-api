package org.stuvvion.stuvpayments.collections.application

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import org.stuvvion.stuvpayments.accounts.api.GatewayCredentials
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.collections.api.ReceivableFilter
import org.stuvvion.stuvpayments.collections.domain.CollectionCalendar
import org.stuvvion.stuvpayments.collections.domain.CollectionSummary
import org.stuvvion.stuvpayments.collections.domain.DailyClose
import org.stuvvion.stuvpayments.collections.domain.Incident
import org.stuvvion.stuvpayments.collections.domain.IncidentKind
import org.stuvvion.stuvpayments.collections.domain.Obligation
import org.stuvvion.stuvpayments.collections.domain.ObligationStatus
import org.stuvvion.stuvpayments.collections.domain.Payment
import org.stuvvion.stuvpayments.collections.domain.PaymentLink
import org.stuvvion.stuvpayments.collections.domain.PaymentReportRow
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice

class StoredObligation(val obligation: Obligation, val requestHash: String)

class FoundObligations(val count: Long, val totalCents: Long, val items: List<Obligation>)

interface CollectionRepository {
    /** false si ya existe esa clave de idempotencia o esa referencia. */
    suspend fun insertObligation(o: Obligation, idempotencyKey: String, requestHash: String): Boolean
    suspend fun byIdempotencyKey(organizationId: UUID, key: String): StoredObligation?
    suspend fun obligation(organizationId: UUID, id: UUID): Obligation?
    suspend fun obligationByToken(token: String): Obligation?
    /** Bloquea la fila: serializa enlaces, pagos y anulaciones de una misma obligación. */
    suspend fun lockObligation(id: UUID): Obligation?
    suspend fun obligationByReference(organizationId: UUID, reference: String): Obligation?
    suspend fun setBuyer(id: UUID, buyer: Buyer, at: Instant)
    suspend fun setPayer(id: UUID, name: String, email: String, at: Instant)
    suspend fun setStatus(id: UUID, status: ObligationStatus, at: Instant)
    suspend fun obligations(organizationId: UUID, status: ObligationStatus?, before: Obligation?, limit: Int): List<Obligation>

    suspend fun summary(organizationId: UUID): CollectionSummary

    suspend fun pendingDueOn(organizationId: UUID, date: LocalDate, after: UUID?, limit: Int): List<Obligation>
    /** Total y primeras [limit] filas que cumplen [filter]. */
    suspend fun search(organizationId: UUID, filter: ReceivableFilter, limit: Int): FoundObligations

    suspend fun openLink(obligationId: UUID): PaymentLink?
    suspend fun link(organizationId: UUID, id: UUID): PaymentLink?
    suspend fun insertLink(link: PaymentLink)
    suspend fun setLinkUrl(id: UUID, url: String)
    suspend fun closeLink(id: UUID)

    suspend fun insertNotice(organizationId: UUID, notice: ProviderNotice, at: Instant)
    suspend fun wasReversed(organizationId: UUID, providerTx: String): Boolean
    suspend fun paymentByTx(organizationId: UUID, providerTx: String): Payment?
    /** Bloquea la fila hasta el fin de la transacción. */
    suspend fun lockPaymentByTx(organizationId: UUID, providerTx: String): Payment?
    suspend fun payments(obligationId: UUID): List<Payment>
    suspend fun unsettled(organizationId: UUID, limit: Int): List<Payment>
    suspend fun insertPayment(p: Payment)
    suspend fun payment(organizationId: UUID, id: UUID): Payment?
    suspend fun setRefundRequested(id: UUID, at: Instant?)
    suspend fun reversePayment(id: UUID, at: Instant, businessDate: LocalDate)
    suspend fun settlePayment(id: UUID, netCents: Long, at: Instant)

    /** Idempotente por tipo y transacción. */
    suspend fun openIncident(organizationId: UUID, kind: IncidentKind, providerTx: String, obligationId: UUID?, detail: String, at: Instant)
    suspend fun incidents(organizationId: UUID, resolved: Boolean, limit: Int): List<Incident>
    suspend fun incident(organizationId: UUID, id: UUID): Incident?
    suspend fun resolveIncident(organizationId: UUID, id: UUID, by: String, resolution: String, at: Instant): Boolean

    suspend fun requiresBuyer(organizationId: UUID): Boolean
    suspend fun saveRequiresBuyer(organizationId: UUID, required: Boolean)
    /** Aviso de privacidad, o vacío. */
    suspend fun privacyUrl(organizationId: UUID): String
    suspend fun savePrivacyUrl(organizationId: UUID, url: String)
    suspend fun calendar(organizationId: UUID): CollectionCalendar?
    suspend fun saveCalendar(organizationId: UUID, calendar: CollectionCalendar, by: String, at: Instant)
    suspend fun dailyCloses(organizationId: UUID, from: LocalDate, to: LocalDate): List<DailyClose>
    /** Pagos cobrados o devueltos en esos días contables. */
    fun paymentReport(organizationId: UUID, from: LocalDate, to: LocalDate): Flow<PaymentReportRow>
    /** Serializa los avisos de una misma transacción hasta que termine la transacción de base de datos. */
    suspend fun lockTransaction(organizationId: UUID, providerTx: String)
}

class LinkRequest(
    val credentials: GatewayCredentials, val link: PaymentLink, val obligation: Obligation, val lifetimeSeconds: Long, val pageUrl: String,
    val payer: PayerDevice = PayerDevice(),
)

/** Desde dónde paga: PlacetoPay lo exige. */
class PayerDevice(val ip: String = "127.0.0.1", val userAgent: String = "unknown")

interface LinkGateway {
    /** Devuelve la dirección de pago. @throws org.stuvvion.stuvpayments.shared.domain.ProviderException */
    suspend fun create(request: LinkRequest): String
}

enum class RefundOutcome { DONE, /** Lo confirmará un aviso. */ PENDING, REJECTED }

interface RefundGateway {
    /** Devuelve el total de una transacción. @throws org.stuvvion.stuvpayments.shared.domain.ProviderException si no se sabe qué pasó. */
    suspend fun refund(credentials: GatewayCredentials, providerTx: String): RefundOutcome
}

interface NoticeVerifier {
    /** null si el aviso no es auténtico para esa cuenta. [headers] con el nombre en minúsculas. Algunas pasarelas obligan a consultarles o a cobrar aquí. */
    suspend fun verify(credentials: GatewayCredentials, body: String, headers: Map<String, String> = emptyMap()): ProviderNotice?
}

interface PaymentGateway : LinkGateway, RefundGateway, NoticeVerifier {
    val provider: String
}
