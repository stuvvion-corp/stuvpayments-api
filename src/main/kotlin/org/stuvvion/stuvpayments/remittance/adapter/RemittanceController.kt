package org.stuvvion.stuvpayments.remittance.adapter

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.remittance.application.RemittanceService
import org.stuvvion.stuvpayments.remittance.application.TransferView
import org.stuvvion.stuvpayments.remittance.domain.Beneficiary
import org.stuvvion.stuvpayments.remittance.domain.Direction
import org.stuvvion.stuvpayments.remittance.domain.PayoutMethod
import org.stuvvion.stuvpayments.remittance.domain.Quote
import org.stuvvion.stuvpayments.remittance.domain.TransferStatus
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner

class BeneficiaryRequest(val name: String, val country: String, val method: PayoutMethod, val document: String, val account: String? = null)
class QuoteRequest(val beneficiaryId: UUID, val direction: Direction, val amountCents: Long, val currency: String = "USD")
class SendRequest(val quoteId: UUID)

data class RemittanceStatus(val enabled: Boolean, val provider: String?, val simulated: Boolean)
/** Documento y cuenta salen ocultos salvo los últimos cuatro caracteres. */
data class BeneficiaryResponse(val id: UUID, val name: String, val country: String, val method: PayoutMethod, val document: String, val account: String?)
data class QuoteResponse(val id: UUID, val direction: Direction, val amountCents: Long, val feeCents: Long, val currency: String, val rate: BigDecimal, val receiveAmount: BigDecimal, val expiresAt: Instant)
data class TransferEventResponse(val status: TransferStatus, val at: Instant)
data class TransferResponse(
    val id: UUID, val status: TransferStatus, val providerReference: String?, val beneficiary: BeneficiaryResponse, val quote: QuoteResponse, val createdAt: Instant,
    val events: List<TransferEventResponse>,
)

/** Todo es del propietario: son datos personales y órdenes de dinero. */
@RestController
@RequestMapping("/api/v1/remittances")
class RemittanceController(private val remittances: RemittanceService) {
    @GetMapping("/status")
    suspend fun status(auth: Authentication): RemittanceStatus {
        auth.organizationId()
        return RemittanceStatus(remittances.providerName != null, remittances.providerName, remittances.simulated)
    }

    @GetMapping("/beneficiaries")
    suspend fun beneficiaries(auth: Authentication) = remittances.beneficiaries(auth.owner()).map { it.view() }

    @PostMapping("/beneficiaries")
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun addBeneficiary(auth: Authentication, @RequestBody b: BeneficiaryRequest) =
        remittances.addBeneficiary(auth.owner(), b.name, b.country, b.method, b.document, b.account).view()

    @PostMapping("/quotes")
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun quote(auth: Authentication, @RequestBody b: QuoteRequest) = remittances.quote(auth.owner(), b.beneficiaryId, b.direction, b.amountCents, b.currency).view()

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun send(auth: Authentication, @RequestBody b: SendRequest) = remittances.send(auth.owner(), b.quoteId, auth.name).view()

    @GetMapping
    suspend fun list(auth: Authentication) = remittances.list(auth.owner(), 50).map { it.view() }

    @GetMapping("/{id}")
    suspend fun detail(auth: Authentication, @PathVariable id: UUID) = remittances.detail(auth.owner(), id).view()

    @PostMapping("/{id}/refresh")
    suspend fun refresh(auth: Authentication, @PathVariable id: UUID) = remittances.refresh(auth.owner(), id).view()

    @PostMapping("/{id}/cancel")
    suspend fun cancel(auth: Authentication, @PathVariable id: UUID) = remittances.cancel(auth.owner(), id).view()

    private fun masked(v: String) = "••••" + v.takeLast(4)
    private fun Beneficiary.view() = BeneficiaryResponse(id, name, country, method, masked(document), account?.let(::masked))
    private fun Quote.view() = QuoteResponse(id, direction, amountCents, feeCents, currency, rate, receiveAmount, expiresAt)
    private fun TransferView.view() = TransferResponse(
        transfer.id, transfer.status, transfer.providerReference, beneficiary.view(), quote.view(), transfer.createdAt, events.map { TransferEventResponse(it.status, it.at) },
    )
}
