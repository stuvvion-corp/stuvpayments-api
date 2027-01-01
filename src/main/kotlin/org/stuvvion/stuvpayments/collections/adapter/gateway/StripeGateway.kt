package org.stuvvion.stuvpayments.collections.adapter.gateway

import java.net.URLEncoder
import java.time.Clock
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import org.springframework.http.MediaType
import org.stuvvion.stuvpayments.accounts.api.GatewayCredentials
import org.stuvvion.stuvpayments.collections.application.LinkRequest
import org.stuvvion.stuvpayments.collections.application.PaymentGateway
import org.stuvvion.stuvpayments.collections.application.RefundOutcome
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice.Meaning

/**
 * Stripe Checkout con la cuenta de cada cliente. La transacción es el PaymentIntent. Los eventos que hay que registrar:
 * checkout.session.completed, checkout.session.async_payment_succeeded, charge.refunded y charge.dispute.created.
 */
class StripeGateway(private val http: GatewayHttp, private val base: String, private val clock: Clock) : PaymentGateway {
    override val provider = "stripe"

    override suspend fun create(request: LinkRequest): String {
        val o = request.obligation
        val id = request.link.id.toString()
        val reply = post(request.credentials, "/v1/checkout/sessions", "link-$id", mapOf(
            "mode" to "payment", "client_reference_id" to id, "success_url" to request.pageUrl, "cancel_url" to request.pageUrl,
            "customer_email" to o.payerEmail, "expires_at" to clock.instant().epochSecond.plus(request.lifetimeSeconds).toString(),
            "line_items[0][quantity]" to "1", "line_items[0][price_data][currency]" to "usd",
            "line_items[0][price_data][unit_amount]" to o.amountCents.toString(), "line_items[0][price_data][product_data][name]" to o.concept,
        ))
        return reply.body.str("url")?.takeIf { reply.ok && it.startsWith("https://") } ?: throw http.failure("http ${reply.status}")
    }

    override suspend fun refund(credentials: GatewayCredentials, providerTx: String): RefundOutcome {
        val reply = post(credentials, "/v1/refunds", "refund-$providerTx", mapOf("payment_intent" to providerTx))
        return when (reply.body.str("status")?.takeIf { reply.ok }) {
            "succeeded" -> RefundOutcome.DONE
            "pending" -> RefundOutcome.PENDING
            else -> RefundOutcome.REJECTED
        }
    }

    override suspend fun verify(credentials: GatewayCredentials, body: String, headers: Map<String, String>): ProviderNotice? {
        if (!signed(credentials.extra["webhookSecret"] ?: return null, headers["stripe-signature"] ?: return null, body)) return null
        val event = parse(body)
        val eventId = event.str("id") ?: return null
        // Un aviso de prueba no paga un cobro real.
        if (event.str("livemode") != credentials.live.toString()) return null
        val data = event.obj("data")?.obj("object") ?: return null
        val intent = data.str("payment_intent")
        val other = ProviderNotice.of(Meaning.OTHER, eventId)
        if (intent == null) return other
        return when (event.str("type")) {
            "checkout.session.completed", "checkout.session.async_payment_succeeded" ->
                if (data.str("payment_status") != "paid" || data.str("currency") != "usd") other
                else ProviderNotice.of(Meaning.APPROVED, intent, data.str("client_reference_id"), data.str("amount_total")?.toLongOrNull())
            "charge.refunded" -> ProviderNotice.of(if (data.str("refunded") == "true") Meaning.REVERSED else Meaning.PARTIAL_REFUND, intent)
            "charge.dispute.created" -> ProviderNotice.of(Meaning.DISPUTE, intent)
            else -> other
        }
    }

    private fun signed(secret: String, header: String, body: String): Boolean {
        val parts = header.split(',').map { it.trim().split('=', limit = 2) }.filter { it.size == 2 }
        val time = parts.firstOrNull { it[0] == "t" }?.get(1)?.toLongOrNull() ?: return false
        if (abs(clock.instant().epochSecond - time) > TOLERANCE_SECONDS) return false
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
        val expected = mac.doFinal("$time.$body".toByteArray()).hex()
        return parts.any { it[0] == "v1" && sameText(expected, it[1]) }
    }

    private suspend fun post(c: GatewayCredentials, path: String, idempotencyKey: String, form: Map<String, String>) = http.call(
        base + path, form.entries.joinToString("&") { "${encode(it.key)}=${encode(it.value)}" },
        { setBearerAuth(c.secret); set("Idempotency-Key", idempotencyKey) }, MediaType.APPLICATION_FORM_URLENCODED,
    )

    private fun encode(v: String) = URLEncoder.encode(v, Charsets.UTF_8)

    private companion object { const val TOLERANCE_SECONDS = 300L }
}
