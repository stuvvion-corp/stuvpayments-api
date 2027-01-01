package org.stuvvion.stuvpayments.collections.adapter.web

import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.math.BigDecimal
import java.util.UUID
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.accounts.api.GatewayAccountsApi
import org.stuvvion.stuvpayments.collections.api.STORE_REFERENCE
import org.stuvvion.stuvpayments.collections.application.NewObligation
import org.stuvvion.stuvpayments.collections.application.ObligationService
import org.stuvvion.stuvpayments.collections.application.PaymentLinkService
import org.stuvvion.stuvpayments.collections.application.PaymentService
import org.stuvvion.stuvpayments.collections.domain.Obligation
import org.stuvvion.stuvpayments.collections.domain.ObligationStatus
import org.stuvvion.stuvpayments.collections.domain.PaymentStatus
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

class StoreChargeRequest(
    val reference: UUID,
    @field:Min(1) @field:Max(100_000_000_00) val amountCents: Long,
    val vatPercent: BigDecimal,
    @field:NotBlank @field:Size(max = 200) val description: String,
    @field:NotBlank @field:Size(max = 200) val payerEmail: String,
    @field:Size(max = 100) val payerName: String = "",
    /** A dónde vuelve quien paga. */
    val returnUrl: String,
)

/** [status]: PENDING, PAID, CANCELLED o REFUNDED. [url]: la página donde se paga. */
class StoreChargeResponse(val status: String, val amountCents: Long, val url: String)

/**
 * Cobros que otro producto de STUVVION (StuvCommerce) pide en nombre de un comercio, con su cuenta de servicio. El comprador paga en la
 * pasarela que el comercio conectó, y quien pidió el cobro consulta aquí cómo quedó. Estos cobros no se facturan aquí: factura la tienda.
 */
@RestController
@RequestMapping("/api/v1/service/organizations/{organizationId}/charges")
class StoreChargeController(
    private val obligations: ObligationService, private val links: PaymentLinkService, private val payments: PaymentService, private val accounts: GatewayAccountsApi,
) {
    @PostMapping
    suspend fun create(@PathVariable organizationId: UUID, @Valid @RequestBody body: StoreChargeRequest): StoreChargeResponse {
        accounts.active(organizationId) ?: throw ConflictException("card payments are not enabled")
        val input = NewObligation(
            STORE_REFERENCE + body.reference, body.payerName.ifBlank { body.payerEmail.substringBefore('@') }, body.payerEmail, body.description,
            body.amountCents, body.vatPercent, null, null, body.returnUrl,
        )
        return view(obligations.create(organizationId, "store-${body.reference}", input, enforceBuyer = false))
    }

    @GetMapping("/{reference}")
    suspend fun get(@PathVariable organizationId: UUID, @PathVariable reference: UUID): StoreChargeResponse = view(find(organizationId, reference))

    /** Deja de poder pagarse. Si ya se había pagado responde 409 y manda el estado que devuelva la consulta. */
    @PostMapping("/{reference}/cancel")
    suspend fun cancel(@PathVariable organizationId: UUID, @PathVariable reference: UUID): StoreChargeResponse =
        view(obligations.cancel(organizationId, find(organizationId, reference).id))

    /** PAID en la respuesta: la pasarela aún no confirma la devolución; hay que volver a consultar. */
    @PostMapping("/{reference}/refund")
    suspend fun refund(@PathVariable organizationId: UUID, @PathVariable reference: UUID): StoreChargeResponse {
        val charge = find(organizationId, reference)
        if (charge.status == ObligationStatus.REFUNDED) return view(charge)
        val payment = obligations.detail(organizationId, charge.id).payments.firstOrNull { !it.excess && it.status == PaymentStatus.APPROVED }
            ?: throw ConflictException("the charge has not been paid")
        payments.refund(organizationId, payment.id)
        return view(find(organizationId, reference))
    }

    private suspend fun find(org: UUID, reference: UUID) = obligations.byReference(org, STORE_REFERENCE + reference) ?: throw NotFoundException("charge")
    private fun view(o: Obligation) = StoreChargeResponse(o.status.name, o.amountCents, links.pageUrl(o))
}
