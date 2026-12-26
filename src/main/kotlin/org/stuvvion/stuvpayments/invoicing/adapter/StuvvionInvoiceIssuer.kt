package org.stuvvion.stuvpayments.invoicing.adapter

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import org.stuvvion.stuvpayments.shared.adapter.ManagementTokens
import org.stuvvion.stuvpayments.shared.adapter.ManagementUnavailable
import org.springframework.http.MediaType
import org.springframework.web.reactive.function.client.WebClient
import org.stuvvion.stuvpayments.collections.api.BuyerIdType
import org.stuvvion.stuvpayments.invoicing.application.EmissionPoint
import org.stuvvion.stuvpayments.invoicing.application.InvoiceDraft
import org.stuvvion.stuvpayments.invoicing.application.InvoiceIssuer
import org.stuvvion.stuvpayments.invoicing.application.IssueReply
import org.stuvvion.stuvpayments.invoicing.domain.AccessKey
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.Money

/** API de STUVVION Facturación. [web] debe admitir respuestas de varios MB, por el PDF. */
class StuvvionInvoiceIssuer(private val web: WebClient, private val url: String, private val tokens: ManagementTokens) : InvoiceIssuer {
    private val log = LoggerFactory.getLogger(javaClass)
    private class Reply(val status: Int, val body: ByteArray)
    private class Unreachable(message: String) : RuntimeException(message)

    override val configured get() = url.isNotBlank() && tokens.configured

    override fun request(draft: InvoiceDraft): String? {
        val vat = VAT[draft.vatPercent.stripTrailingZeros().toPlainString()] ?: return null
        val b = draft.buyer
        return buildJsonObject {
            put("emissionPointId", draft.emissionPointId.toString())
            put("issueDate", draft.issueDate.toString())
            putJsonObject("buyer") {
                put("idType", when (b?.idType) { BuyerIdType.RUC -> "04"; BuyerIdType.CEDULA -> "05"; BuyerIdType.PASSPORT -> "06"; BuyerIdType.FOREIGN -> "08"; null -> FINAL_CONSUMER })
                put("id", b?.idNumber ?: "9999999999999"); put("name", b?.name ?: "CONSUMIDOR FINAL"); b?.address?.let { put("address", it) }; if (draft.email.isNotEmpty()) put("email", draft.email)
            }
            putJsonArray("lines") {
                addJsonObject { put("mainCode", draft.reference.take(25)); put("description", draft.description); put("quantity", "1"); put("unitPrice", money(draft.amount.netCents)); put("vat", vat) }
            }
            putJsonArray("payments") { addJsonObject { put("method", METHODS[draft.channel] ?: "20"); put("total", money(draft.amount.totalCents)) } }
            putJsonObject("additionalInfo") { put("Referencia", draft.reference) }
        }.toString()
    }

    override fun creditNoteRequest(invoiceRequest: String, invoiceKey: AccessKey, issueDate: LocalDate): String? {
        val invoice = Json.parseToJsonElement(invoiceRequest).jsonObject
        if (invoice.getValue("buyer").jsonObject.str("idType") == FINAL_CONSUMER) return null
        return buildJsonObject {
            put("emissionPointId", invoice.getValue("emissionPointId"))
            putJsonObject("data") {
                put("issueDate", issueDate.toString()); put("buyer", invoice.getValue("buyer")); put("reason", "Devolución del pago"); put("lines", invoice.getValue("lines"))
                putJsonObject("support") { put("docCode", "01"); put("number", invoiceKey.number); put("issueDate", invoiceKey.issueDate.toString()) }
                putJsonObject("additionalInfo") {
                    (invoice["additionalInfo"] as? JsonObject)?.forEach { (k, v) -> put(k, v) }
                    // En las notas de crédito, Facturación toma de aquí el correo al que envía el comprobante.
                    invoice.getValue("buyer").jsonObject.str("email")?.let { put("Email", it) }
                }
            }
        }.toString()
    }

    override suspend fun issue(organizationId: UUID, idempotencyKey: String, request: String): IssueReply = post(organizationId, "invoices", idempotencyKey, request)
    override suspend fun issueCreditNote(organizationId: UUID, idempotencyKey: String, request: String): IssueReply = post(organizationId, "credit-notes", idempotencyKey, request)

    private suspend fun post(organizationId: UUID, path: String, idempotencyKey: String, request: String): IssueReply = document {
        call(organizationId) { token ->
            web.post().uri("$url/api/v1/$path").headers { it.setBearerAuth(token); it.set("Idempotency-Key", idempotencyKey) }.contentType(MediaType.APPLICATION_JSON).bodyValue(request)
        }
    }

    override suspend fun status(organizationId: UUID, id: UUID): IssueReply = document { get(organizationId, "/api/v1/invoices/$id") }

    override suspend fun pdf(organizationId: UUID, id: UUID): ByteArray = require(organizationId, "/api/v1/invoices/$id/ride.pdf")

    override suspend fun emissionPoints(organizationId: UUID): List<EmissionPoint> = list(require(organizationId, "/api/v1/issuers")).flatMap { issuer ->
        val environment = issuer.str("environment")?.toIntOrNull() ?: 1
        list(require(organizationId, "/api/v1/issuers/${issuer.uuid("id")}/emission-points")).filter { it.str("active") == "true" }.map {
            val name = issuer.str("tradeName") ?: issuer.str("legalName").orEmpty()
            EmissionPoint(it.uuid("id"), "${it.str("establishmentCode")}-${it.str("code")} · $name" + if (environment == 2) "" else " (pruebas)", environment, issuer.str("hasCertificate") == "true")
        }
    }

    private suspend fun document(send: suspend () -> Reply): IssueReply {
        val r = try { send() } catch (e: Unreachable) { return IssueReply.Unavailable(e.message!!) }
        val o = parse(r.body) as? JsonObject
        if (r.status in 400..499 && r.status != 429) return IssueReply.Refused(r.status, "http_${r.status}" + o?.str("detail")?.let { ": $it" }.orEmpty())
        val id = o?.str("id")?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (r.status !in 200..299 || id == null) return IssueReply.Unavailable("http_${r.status}")
        val outcome = when (o.str("state")) {
            "AUTHORIZED" -> IssueReply.Outcome.AUTHORIZED
            "NOT_AUTHORIZED", "RETURNED", "FAILED", "VALIDATION_FAILED" -> IssueReply.Outcome.REJECTED
            else -> IssueReply.Outcome.IN_PROGRESS
        }
        return IssueReply.Issued(id, outcome, o.str("accessKey"), o.str("authorizationNumber"), o.str("authorizedAt")?.let { runCatching { Instant.parse(it) }.getOrNull() }, o.str("lastError"))
    }

    private suspend fun require(organizationId: UUID, path: String): ByteArray {
        val r = try { get(organizationId, path) } catch (e: Unreachable) { null }
        if (r == null || r.status !in 200..299) throw ConflictException("electronic invoicing is not available")
        return r.body
    }

    private suspend fun get(organizationId: UUID, path: String): Reply = call(organizationId) { token -> web.get().uri("$url$path").headers { it.setBearerAuth(token) } }

    private suspend fun call(organizationId: UUID, request: (String) -> WebClient.RequestHeadersSpec<*>): Reply = try {
        request(tokens.forOrganization(organizationId))
            .exchangeToMono { r -> r.bodyToMono(ByteArray::class.java).defaultIfEmpty(ByteArray(0)).map { Reply(r.statusCode().value(), it) } }.timeout(TIMEOUT).awaitSingle()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ManagementUnavailable) {
        throw unreachable(e.message!!)
    } catch (e: Exception) {
        throw unreachable(e.javaClass.simpleName)
    }

    private fun unreachable(reason: String) = Unreachable(reason).also { log.error("invoicing request failed: {}", reason) }
    private fun money(cents: Long) = Money.decimal(cents).toPlainString()
    private fun parse(body: ByteArray): JsonElement? = runCatching { Json.parseToJsonElement(body.decodeToString()) }.getOrNull()
    private fun list(body: ByteArray): List<JsonObject> = (parse(body) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.uuid(k: String): UUID = UUID.fromString(str(k))

    private companion object {
        const val FINAL_CONSUMER = "07"
        val TIMEOUT: Duration = Duration.ofSeconds(20)
        val VAT = mapOf("0" to "ZERO", "5" to "FIVE", "12" to "TWELVE", "13" to "THIRTEEN", "14" to "FOURTEEN", "15" to "FIFTEEN")
        /** Formas de pago del SRI. Nuvei no dice en su aviso si la tarjeta es de débito (16): toda tarjeta va como crédito (19), igual que en Management. */
        val METHODS = mapOf("CARD" to "19", "CASH" to "01", "TRANSFER" to "20")
    }
}
