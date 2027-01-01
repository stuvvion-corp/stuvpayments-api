package org.stuvvion.stuvpayments.collections.adapter.gateway

import org.stuvvion.stuvpayments.accounts.api.GatewayCredentials
import org.stuvvion.stuvpayments.collections.application.LinkGateway
import org.stuvvion.stuvpayments.collections.application.LinkRequest
import org.stuvvion.stuvpayments.collections.application.NoticeVerifier
import org.stuvvion.stuvpayments.collections.application.PaymentGateway
import org.stuvvion.stuvpayments.collections.application.RefundGateway
import org.stuvvion.stuvpayments.collections.application.RefundOutcome
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice

/** Envía cada operación a la pasarela de la cuenta con la que se cobra. Una pasarela nueva se añade a la lista en WiringConfig. */
class GatewayRouter(gateways: List<PaymentGateway>) : LinkGateway, RefundGateway, NoticeVerifier {
    private val byProvider = gateways.associateBy { it.provider }
    val providers: Set<String> get() = byProvider.keys

    private fun of(c: GatewayCredentials) = checkNotNull(byProvider[c.provider]) { "unknown gateway ${c.provider}" }

    override suspend fun create(request: LinkRequest): String = of(request.credentials).create(request)
    override suspend fun refund(credentials: GatewayCredentials, providerTx: String): RefundOutcome = of(credentials).refund(credentials, providerTx)
    override suspend fun verify(credentials: GatewayCredentials, body: String, headers: Map<String, String>): ProviderNotice? = of(credentials).verify(credentials, body, headers)
}
