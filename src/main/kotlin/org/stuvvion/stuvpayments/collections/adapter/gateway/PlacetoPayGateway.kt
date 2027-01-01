package org.stuvvion.stuvpayments.collections.adapter.gateway

import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.stuvvion.stuvpayments.accounts.api.GatewayCredentials
import org.stuvvion.stuvpayments.collections.application.LinkRequest
import org.stuvvion.stuvpayments.collections.application.PaymentGateway
import org.stuvvion.stuvpayments.collections.application.RefundOutcome
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice.Meaning
import org.stuvvion.stuvpayments.shared.domain.Money

/**
 * Checkout de PlacetoPay con la cuenta de cada cliente (docs.placetopay.dev/checkout). La transacción es `internalReference`.
 * El aviso solo dice qué sesión cambió: el resultado se consulta siempre a PlacetoPay.
 */
class PlacetoPayGateway(private val http: GatewayHttp, private val clock: Clock) : PaymentGateway {
    override val provider = "placetopay"
    private val random = SecureRandom()

    override suspend fun create(request: LinkRequest): String {
        val c = request.credentials
        val o = request.obligation
        val total = Money.decimal(o.amountCents)
        val taxable = total.divide(BigDecimal.ONE + o.vatPercent.movePointLeft(2), 2, RoundingMode.HALF_UP)
        val names = o.payerName.split(' ', limit = 2)
        val reply = post(c, "/api/session") {
            put("locale", "es_EC")
            putJsonObject("buyer") { put("name", names.first()); put("surname", names.last()); put("email", o.payerEmail) }
            putJsonObject("payment") {
                // PlacetoPay admite 32 caracteres: el identificador del enlace sin guiones.
                put("reference", request.link.id.toString().replace("-", "")); put("description", o.concept.take(250))
                putJsonObject("amount") {
                    put("currency", "USD"); put("total", total)
                    if (o.vatPercent.signum() > 0) putJsonArray("taxes") { addJsonObject { put("kind", "valueAddedTax"); put("amount", total - taxable); put("base", taxable) } }
                }
            }
            put("expiration", ISO.format(clock.instant().plusSeconds(request.lifetimeSeconds).truncatedTo(ChronoUnit.SECONDS).atOffset(ZoneOffset.UTC)))
            put("returnUrl", request.pageUrl); put("ipAddress", request.payer.ip); put("userAgent", request.payer.userAgent)
        }
        val url = reply.body.str("processUrl")
        return url?.takeIf { reply.ok && it.startsWith("https://") } ?: throw http.failure("http ${reply.status}")
    }

    override suspend fun refund(credentials: GatewayCredentials, providerTx: String): RefundOutcome {
        val reference = providerTx.toLongOrNull() ?: return RefundOutcome.REJECTED
        val reply = post(credentials, "/api/reverse") { put("internalReference", reference) }
        return if (reply.ok && reply.body.obj("status")?.str("status") == "APPROVED") RefundOutcome.DONE else RefundOutcome.REJECTED
    }

    override suspend fun verify(credentials: GatewayCredentials, body: String, headers: Map<String, String>): ProviderNotice? {
        val notice = parse(body)
        val requestId = notice.str("requestId")?.toLongOrNull() ?: return null
        val status = notice.obj("status") ?: return null
        val signature = notice.str("signature") ?: return null
        val content = "$requestId${status.str("status")}${status.str("date")}${credentials.secret}".toByteArray()
        val expected = if (signature.startsWith("sha256:")) "sha256:" + digest("SHA-256", content).hex() else digest("SHA-1", content).hex()
        if (!sameText(expected, signature)) return null
        val reply = post(credentials, "/api/session/$requestId") {}
        if (!reply.ok) throw http.failure("query http ${reply.status}")
        val other = ProviderNotice.of(Meaning.OTHER, "session-$requestId")
        val paid = reply.body.list("payment").firstOrNull { it.obj("status")?.str("status") == "APPROVED" } ?: return other
        val id = paid.str("internalReference") ?: return other
        if (paid.str("refunded") == "true") return ProviderNotice.of(Meaning.REVERSED, id)
        val link = paid.str("reference")?.takeIf(HEX::matches)?.replace(HEX, "$1-$2-$3-$4-$5")
        val amount = paid.obj("amount")?.let { a -> a.obj("to") ?: a.obj("from") }
        if (amount?.str("currency") != "USD") return other
        return ProviderNotice.of(Meaning.APPROVED, id, link, amount.str("total")?.let(Money::cents), paid.str("authorization")?.take(50))
    }

    private suspend fun post(c: GatewayCredentials, path: String, fields: JsonObjectBuilder.() -> Unit) =
        http.call(c.extra.getValue("baseUrl").trimEnd('/') + path, buildJsonObject { put("auth", auth(c)); fields() }.toString(), {})

    /** tranKey = Base64(SHA-256(nonce + seed + secretKey)), con el nonce sin codificar. */
    private fun auth(c: GatewayCredentials): JsonObject {
        val nonce = ByteArray(16).also(random::nextBytes).hex()
        val seed = ISO.format(clock.instant().truncatedTo(ChronoUnit.SECONDS).atOffset(ZoneOffset.UTC))
        return buildJsonObject {
            put("login", c.publicKey); put("seed", seed)
            put("nonce", Base64.getEncoder().encodeToString(nonce.toByteArray()))
            put("tranKey", Base64.getEncoder().encodeToString(digest("SHA-256", (nonce + seed + c.secret).toByteArray())))
        }
    }

    private fun digest(algorithm: String, data: ByteArray) = MessageDigest.getInstance(algorithm).digest(data)

    private companion object {
        val ISO: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx")
        val HEX = Regex("^([0-9a-f]{8})([0-9a-f]{4})([0-9a-f]{4})([0-9a-f]{4})([0-9a-f]{12})$")
    }
}
