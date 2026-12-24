package org.stuvvion.stuvpayments.collections.adapter.web

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.collections.application.NewObligation
import org.stuvvion.stuvpayments.collections.application.ObligationService
import org.stuvvion.stuvpayments.collections.application.PaymentLinkService
import org.stuvvion.stuvpayments.collections.application.PaymentService
import org.stuvvion.stuvpayments.collections.domain.CollectionSummary
import org.stuvvion.stuvpayments.collections.domain.Incident
import org.stuvvion.stuvpayments.collections.domain.IncidentKind
import org.stuvvion.stuvpayments.collections.domain.Obligation
import org.stuvvion.stuvpayments.collections.domain.ObligationStatus
import org.stuvvion.stuvpayments.collections.domain.Payment
import org.stuvvion.stuvpayments.collections.domain.PaymentChannel
import org.stuvvion.stuvpayments.collections.domain.PaymentStatus
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner

/** [amountCents] es el total con IVA incluido. [vatPercent] es obligatorio: depende de lo que se cobra. [buyer]: a nombre de quién va la factura; sin él, consumidor final. */
class ObligationRequest(
    val reference: String, val payerName: String, val payerEmail: String, val concept: String, val amountCents: Long, val vatPercent: BigDecimal, val dueDate: LocalDate?,
    val buyer: Buyer? = null, val returnUrl: String? = null,
)

data class ObligationResponse(
    val id: UUID, val reference: String, val payerName: String, val payerEmail: String, val concept: String, val amountCents: Long, val vatPercent: BigDecimal,
    val dueDate: LocalDate?, val status: ObligationStatus, val paymentUrl: String, val createdAt: Instant, val updatedAt: Instant, val buyer: Buyer?, val returnUrl: String?,
)

data class PaymentResponse(
    val id: UUID, val obligationId: UUID, val providerTransaction: String, val authorizationCode: String?, val amountCents: Long, val excess: Boolean, val status: PaymentStatus,
    val approvedAt: Instant, val reversedAt: Instant?, val settledAt: Instant?, val netCents: Long?,
    val businessDate: LocalDate, val channel: PaymentChannel, val recordedBy: String?, val refundRequestedAt: Instant?,
)

/** [amountCents] debe ser el total de la deuda. [receipt]: número de recibo o de transferencia. */
class DirectPaymentRequest(val channel: PaymentChannel, val amountCents: Long, val receipt: String?)

data class ObligationDetailResponse(val obligation: ObligationResponse, val payments: List<PaymentResponse>)

data class IncidentResponse(
    val id: UUID, val kind: IncidentKind, val providerTransaction: String, val obligationId: UUID?, val detail: String, val createdAt: Instant,
    val resolvedAt: Instant?, val resolvedBy: String?, val resolution: String?,
)

class PayerRequest(val payerName: String, val payerEmail: String)
class ResolutionRequest(val resolution: String)
/** [url] vacía: sin aviso. */
data class PrivacyNoticeBody(val url: String)
/** [requireBuyer]: cada cobro nuevo debe identificar al cliente. */
data class ChargeSettingsBody(val requireBuyer: Boolean)

@RestController
@RequestMapping("/api/v1")
class ObligationController(private val obligations: ObligationService, private val links: PaymentLinkService, private val payments: PaymentService) {

    @GetMapping("/summary")
    suspend fun summary(auth: Authentication): CollectionSummary = obligations.summary(auth.organizationId())

    @GetMapping("/charge-settings")
    suspend fun settings(auth: Authentication) = ChargeSettingsBody(obligations.requiresBuyer(auth.organizationId()))

    @PutMapping("/charge-settings")
    suspend fun save(auth: Authentication, @RequestBody b: ChargeSettingsBody): ChargeSettingsBody { obligations.saveRequiresBuyer(auth.owner(), b.requireBuyer); return b }

    @GetMapping("/privacy-notice")
    suspend fun privacyNotice(auth: Authentication) = PrivacyNoticeBody(obligations.privacyUrl(auth.organizationId()))

    @PutMapping("/privacy-notice")
    suspend fun save(auth: Authentication, @RequestBody b: PrivacyNoticeBody) = PrivacyNoticeBody(obligations.savePrivacyUrl(auth.owner(), b.url))

    /** Cualquier miembro puede crear cobros; anularlos es del propietario. */
    @PostMapping("/obligations")
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun create(auth: Authentication, @RequestHeader("Idempotency-Key") key: String, @RequestBody b: ObligationRequest): ObligationResponse =
        obligations.create(auth.organizationId(), key, NewObligation(b.reference, b.payerName, b.payerEmail, b.concept, b.amountCents, b.vatPercent, b.dueDate, b.buyer, b.returnUrl)).view()

    /** Carga masiva desde un archivo CSV. */
    @PostMapping("/obligations/import", consumes = ["text/csv"])
    suspend fun import(auth: Authentication, @RequestBody csv: String) = obligations.importCsv(auth.organizationId(), csv)

    /** De la más reciente a la más antigua. [before]: id de la última fila recibida. Con [reference] busca solo esa. */
    @GetMapping("/obligations")
    suspend fun list(
        auth: Authentication, @RequestParam(required = false) status: ObligationStatus?, @RequestParam(required = false) before: UUID?, @RequestParam(defaultValue = "50") limit: Int,
        @RequestParam(required = false) reference: String?,
    ): List<ObligationResponse> = if (reference != null) listOfNotNull(obligations.byReference(auth.organizationId(), reference)?.view()) else obligations.list(auth.organizationId(), status, before, limit).map { it.view() }

    @GetMapping("/obligations/{id}")
    suspend fun detail(auth: Authentication, @PathVariable id: UUID): ObligationDetailResponse =
        obligations.detail(auth.organizationId(), id).let { ObligationDetailResponse(it.obligation.view(), it.payments.map { p -> p.view() }) }

    /** Corrige el nombre o el correo de a quién se cobra. */
    @PutMapping("/obligations/{id}/payer")
    suspend fun correctPayer(auth: Authentication, @PathVariable id: UUID, @RequestBody b: PayerRequest): ObligationResponse =
        obligations.correctPayer(auth.owner(), id, b.payerName, b.payerEmail).view()

    @PostMapping("/obligations/{id}/cancel")
    suspend fun cancel(auth: Authentication, @PathVariable id: UUID): ObligationResponse = obligations.cancel(auth.owner(), id).view()

    /** Registra un cobro en efectivo, por transferencia u otro medio propio. */
    @PostMapping("/obligations/{id}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun recordPayment(auth: Authentication, @PathVariable id: UUID, @RequestBody b: DirectPaymentRequest): PaymentResponse =
        payments.recordDirect(auth.organizationId(), id, b.channel, b.amountCents, b.receipt, auth.name).view()

    /** Devuelve el pago completo. Si sigue `APPROVED`, Nuvei lo confirmará después con un aviso. */
    @PostMapping("/payments/{id}/refund")
    suspend fun refund(auth: Authentication, @PathVariable id: UUID): PaymentResponse = payments.refund(auth.owner(), id).view()

    /** Pagos aprobados que Nuvei todavía no ha abonado, del más antiguo al más reciente. */
    @GetMapping("/payments/unsettled")
    suspend fun unsettled(auth: Authentication, @RequestParam(defaultValue = "50") limit: Int): List<PaymentResponse> =
        obligations.unsettled(auth.organizationId(), limit).map { it.view() }

    @GetMapping("/incidents")
    suspend fun incidents(auth: Authentication, @RequestParam(defaultValue = "false") resolved: Boolean, @RequestParam(defaultValue = "50") limit: Int): List<IncidentResponse> =
        obligations.incidents(auth.organizationId(), resolved, limit).map { it.view() }

    @PostMapping("/incidents/{id}/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun resolve(auth: Authentication, @PathVariable id: UUID, @RequestBody body: ResolutionRequest) = obligations.resolveIncident(auth.owner(), id, auth.name, body.resolution)

    private fun Obligation.view() =
        ObligationResponse(id, reference, payerName, payerEmail, concept, amountCents, vatPercent, dueDate, status, links.pageUrl(this), createdAt, updatedAt, buyer, returnUrl)
    private fun Payment.view() = PaymentResponse(id, obligationId, providerTx, authorizationCode, amountCents, excess, status, approvedAt, reversedAt, settledAt, netCents, businessDate, channel, recordedBy, refundRequestedAt)
    private fun Incident.view() = IncidentResponse(id, kind, providerTx, obligationId, detail, createdAt, resolvedAt, resolvedBy, resolution)
}
