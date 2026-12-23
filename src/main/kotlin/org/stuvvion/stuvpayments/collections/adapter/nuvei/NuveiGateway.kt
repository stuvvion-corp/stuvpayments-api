package org.stuvvion.stuvpayments.collections.adapter.nuvei

import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientRequestException
import org.stuvvion.stuvpayments.accounts.api.NuveiCredentials
import org.stuvvion.stuvpayments.collections.application.LinkGateway
import org.stuvvion.stuvpayments.collections.application.LinkRequest
import org.stuvvion.stuvpayments.collections.application.NoticeVerifier
import org.stuvvion.stuvpayments.collections.application.RefundGateway
import org.stuvvion.stuvpayments.collections.application.RefundOutcome
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice
import org.stuvvion.stuvpayments.shared.domain.Money
import org.stuvvion.stuvpayments.shared.domain.ProviderException

/** Nuvei usa un servidor para LinkToPay y otro para el resto de operaciones. */
class NuveiUrls(val links: String, val payments: String)

/**
 * Nuvei Ecuador (Paymentez) con la cuenta de cada cliente: LinkToPay, reembolsos y avisos. Nunca se registran cuerpos ni cabeceras.
 * Contrato: https://developers.paymentez.com/api/
 */
class NuveiGateway(
    private val web: WebClient, private val test: NuveiUrls, private val live: NuveiUrls, private val clock: Clock, private val timeout: Duration = Duration.ofSeconds(20),
) : LinkGateway, RefundGateway, NoticeVerifier {
    private val log = LoggerFactory.getLogger(javaClass)

    override suspend fun create(request: LinkRequest): String {
        val c = request.credentials
        val (status, reply) = post(c, urls(c).links, "/linktopay/init_order/", body(request))
        if (status !in 200..299) throw failure("http $status")
        val url = reply.obj("data")?.obj("payment")?.str("payment_url")
        if (url == null || !url.startsWith("https://")) throw failure("no payment_url")
        return url
    }

    /** Solo el total: Nuvei no documenta la devolución parcial para Ecuador. */
    override suspend fun refund(credentials: NuveiCredentials, providerTx: String): RefundOutcome {
        val (status, reply) = post(credentials, urls(credentials).payments, "/v2/transaction/refund/", buildJsonObject { putJsonObject("transaction") { put("id", providerTx) } })
        if (status >= 500) throw failure("refund http $status")
        return when (reply.str("status")) {
            "success" -> RefundOutcome.DONE
            "pending" -> RefundOutcome.PENDING
            else -> RefundOutcome.REJECTED.also { log.warn("nuvei refund rejected: http {}", status) }
        }
    }

    private fun urls(c: NuveiCredentials) = if (c.live) live else test

    private suspend fun post(c: NuveiCredentials, base: String, path: String, body: JsonObject): Pair<Int, JsonObject> = try {
        web.post().uri(URI.create(base.trimEnd('/') + path))
            .header("Auth-Token", NuveiAuth.token(c.appCode, c.appKey, clock.instant().epochSecond))
            .contentType(MediaType.APPLICATION_JSON).bodyValue(body.toString())
            .exchangeToMono { r -> r.bodyToMono(String::class.java).defaultIfEmpty("").map { r.statusCode().value() to parse(it) } }
            .timeout(timeout).awaitSingle()
    } catch (_: WebClientRequestException) {
        throw failure("unreachable")
    } catch (_: TimeoutException) {
        throw failure("timeout")
    }

    override fun verify(credentials: NuveiCredentials, body: String): ProviderNotice? {
        val root = parse(body)
        val t = root.obj("transaction") ?: return null
        val id = t.str("id")?.takeIf(SAFE_ID::matches) ?: return null
        val user = root.obj("user")?.str("id") ?: return null
        val received = t.str("stoken") ?: return null
        if (t.str("application_code") != credentials.appCode) return null
        val expected = NuveiAuth.stoken(id, credentials.appCode, user, credentials.appKey)
        if (!MessageDigest.isEqual(expected.toByteArray(), received.lowercase().toByteArray())) return null
        val status = t.str("status")?.toIntOrNull() ?: return null
        return ProviderNotice(id, status, t.str("status_detail")?.toIntOrNull(), t.str("dev_reference")?.take(100), t.str("amount")?.let(Money::cents), t.str("authorization_code")?.take(50))
    }

    /** El monto incluye IVA: Nuvei exige el desglose y que cuadre con el total. */
    internal fun body(r: LinkRequest): JsonObject {
        val o = r.obligation
        val total = Money.decimal(o.amountCents)
        val taxable = total.divide(BigDecimal.ONE + o.vatPercent.movePointLeft(2), 2, RoundingMode.HALF_UP)
        val names = o.payerName.split(' ', limit = 2)
        return buildJsonObject {
            putJsonObject("user") { put("id", o.id.toString()); put("email", o.payerEmail); put("name", names.first()); put("last_name", names.last()) }
            putJsonObject("order") {
                put("dev_reference", r.link.id.toString()); put("description", o.concept); put("amount", total)
                put("vat", total - taxable); put("taxable_amount", taxable); put("tax_percentage", o.vatPercent.stripTrailingZeros().toPlainString().toBigDecimal())
                put("installments_type", 0); put("currency", "USD")
            }
            putJsonObject("configuration") {
                put("partial_payment", false); put("expiration_time", r.lifetimeSeconds)
                putJsonArray("allowed_payment_methods") { add("Card") }
                for (k in listOf("success_url", "failure_url", "pending_url", "review_url")) put(k, r.pageUrl)
            }
        }
    }

    private fun failure(reason: String) = ProviderException("nuvei: $reason").also { log.warn("nuvei request failed: {}", reason) }
    private fun parse(body: String): JsonObject = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
    private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private companion object { val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,64}$") }
}
