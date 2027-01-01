package org.stuvvion.stuvpayments.collections.adapter.gateway

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.springframework.http.MediaType
import org.stuvvion.stuvpayments.accounts.api.GatewayCredentials
import org.stuvvion.stuvpayments.collections.application.LinkRequest
import org.stuvvion.stuvpayments.collections.application.PaymentGateway
import org.stuvvion.stuvpayments.collections.application.RefundOutcome
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice.Meaning
import org.stuvvion.stuvpayments.shared.domain.Money

/**
 * PayPal (Orders v2) con la cuenta de cada cliente. La transacción es la captura: el dinero se captura al llegar el aviso de que el pagador aprobó.
 * Los eventos que hay que registrar: CHECKOUT.ORDER.APPROVED, PAYMENT.CAPTURE.COMPLETED, PAYMENT.CAPTURE.REFUNDED, PAYMENT.CAPTURE.REVERSED y CUSTOMER.DISPUTE.CREATED.
 */
class PayPalGateway(private val http: GatewayHttp, private val test: String, private val live: String) : PaymentGateway {
    override val provider = "paypal"

    override suspend fun create(request: LinkRequest): String {
        val c = request.credentials
        val o = request.obligation
        val id = request.link.id.toString()
        val body = buildJsonObject {
            put("intent", "CAPTURE")
            putJsonArray("purchase_units") {
                addJsonObject {
                    put("custom_id", id); put("description", o.concept.take(127))
                    putJsonObject("amount") { put("currency_code", "USD"); put("value", Money.decimal(o.amountCents).toPlainString()) }
                }
            }
            putJsonObject("payment_source") {
                putJsonObject("paypal") {
                    putJsonObject("experience_context") {
                        put("return_url", request.pageUrl); put("cancel_url", request.pageUrl); put("user_action", "PAY_NOW"); put("shipping_preference", "NO_SHIPPING")
                    }
                }
            }
        }
        val reply = post(c, token(c), "/v2/checkout/orders", body.toString(), "link-$id")
        val url = reply.body.list("links").firstOrNull { it.str("rel") in setOf("payer-action", "approve") }?.str("href")
        return url?.takeIf { reply.ok && it.startsWith("https://") } ?: throw http.failure("http ${reply.status}")
    }

    override suspend fun refund(credentials: GatewayCredentials, providerTx: String): RefundOutcome {
        val reply = post(credentials, token(credentials), "/v2/payments/captures/${safe(providerTx) ?: return RefundOutcome.REJECTED}/refund", "{}", "refund-$providerTx")
        return when (reply.body.str("status")?.takeIf { reply.ok }) {
            "COMPLETED" -> RefundOutcome.DONE
            "PENDING" -> RefundOutcome.PENDING
            else -> RefundOutcome.REJECTED
        }
    }

    override suspend fun verify(credentials: GatewayCredentials, body: String, headers: Map<String, String>): ProviderNotice? {
        val event = parse(body)
        val eventId = event.str("id") ?: return null
        val resource = event.obj("resource") ?: return null
        val token = token(credentials)
        if (!authentic(credentials, token, body, headers)) return null
        val other = ProviderNotice.of(Meaning.OTHER, eventId)
        return when (event.str("event_type")) {
            "CHECKOUT.ORDER.APPROVED" -> capture(credentials, token, safe(resource.str("id")) ?: return other) ?: other
            "PAYMENT.CAPTURE.COMPLETED" -> approved(resource) ?: other
            "PAYMENT.CAPTURE.REVERSED" -> resource.str("id")?.let { ProviderNotice.of(Meaning.REVERSED, it) } ?: other
            "PAYMENT.CAPTURE.REFUNDED" -> {
                // El recurso es el reembolso; la captura dice si fue por el total.
                val up = resource.list("links").firstOrNull { it.str("rel") == "up" }?.str("href")
                val captureId = safe(up?.substringAfterLast('/')) ?: return other
                val found = http.call("${base(credentials)}/v2/payments/captures/$captureId", null, { setBearerAuth(token) })
                if (!found.ok) throw http.failure("capture http ${found.status}")
                ProviderNotice.of(if (found.body.str("status") == "REFUNDED") Meaning.REVERSED else Meaning.PARTIAL_REFUND, captureId)
            }
            "CUSTOMER.DISPUTE.CREATED" -> resource.list("disputed_transactions").firstOrNull()?.str("seller_transaction_id")?.let { ProviderNotice.of(Meaning.DISPUTE, it) } ?: other
            else -> other
        }
    }

    /** null si todavía no hay dinero capturado; el aviso de la captura llegará después. */
    private suspend fun capture(c: GatewayCredentials, token: String, orderId: String): ProviderNotice? {
        val reply = post(c, token, "/v2/checkout/orders/$orderId/capture", "{}", "capture-$orderId")
        // 422: ya capturada o rechazada; repetir el aviso no cambiaría nada.
        if (reply.status == 422) return null
        if (!reply.ok) throw http.failure("capture http ${reply.status}")
        return reply.body.list("purchase_units").firstOrNull()?.obj("payments")?.list("captures")?.firstOrNull()?.let(::approved)
    }

    private fun approved(capture: JsonObject): ProviderNotice? {
        val id = capture.str("id") ?: return null
        val amount = capture.obj("amount") ?: return null
        if (capture.str("status") != "COMPLETED" || amount.str("currency_code") != "USD") return null
        return ProviderNotice.of(Meaning.APPROVED, id, capture.str("custom_id"), amount.str("value")?.let(Money::cents))
    }

    /** PayPal firma con certificado y ofrece comprobarlo. El evento va tal cual llegó: reescribirlo rompería la firma. */
    private suspend fun authentic(c: GatewayCredentials, token: String, body: String, headers: Map<String, String>): Boolean {
        val fields = buildJsonObject {
            for ((field, header) in SIGNATURE_HEADERS) put(field, headers[header] ?: return false)
            put("webhook_id", c.extra["webhookId"] ?: return false)
        }
        val reply = post(c, token, "/v1/notifications/verify-webhook-signature", fields.toString().dropLast(1) + ",\"webhook_event\":$body}", null)
        return reply.ok && reply.body.str("verification_status") == "SUCCESS"
    }

    private suspend fun token(c: GatewayCredentials): String {
        val reply = http.call("${base(c)}/v1/oauth2/token", "grant_type=client_credentials", { setBasicAuth(c.publicKey, c.secret) }, MediaType.APPLICATION_FORM_URLENCODED)
        return reply.body.str("access_token")?.takeIf { reply.ok } ?: throw http.failure("token http ${reply.status}")
    }

    private suspend fun post(c: GatewayCredentials, token: String, path: String, body: String, requestId: String?) =
        http.call(base(c) + path, body, { setBearerAuth(token); requestId?.let { set("PayPal-Request-Id", it) } })

    private fun base(c: GatewayCredentials) = if (c.live) live else test
    private fun safe(id: String?) = id?.takeIf(SAFE_ID::matches)

    private companion object {
        val SAFE_ID = Regex("^[A-Za-z0-9-]{1,64}$")
        val SIGNATURE_HEADERS = listOf(
            "auth_algo" to "paypal-auth-algo", "cert_url" to "paypal-cert-url", "transmission_id" to "paypal-transmission-id",
            "transmission_sig" to "paypal-transmission-sig", "transmission_time" to "paypal-transmission-time",
        )
    }
}
