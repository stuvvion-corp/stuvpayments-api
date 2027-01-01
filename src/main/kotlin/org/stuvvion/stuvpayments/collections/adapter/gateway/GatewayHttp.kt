package org.stuvvion.stuvpayments.collections.adapter.gateway

import java.net.URI
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientRequestException
import org.stuvvion.stuvpayments.shared.domain.ProviderException

/** Llamadas a una pasarela. Nunca se registran cuerpos ni cabeceras. */
class GatewayHttp(private val web: WebClient, private val gateway: String, private val timeout: Duration = Duration.ofSeconds(20)) {
    private val log = LoggerFactory.getLogger(javaClass)

    class Reply(val status: Int, val body: JsonObject) { val ok get() = status in 200..299 }

    /** [body] ya serializado; null para consultar. Con un 5xx o sin respuesta no se sabe qué pasó y lanza. */
    suspend fun call(url: String, body: String?, headers: HttpHeaders.() -> Unit, type: MediaType = MediaType.APPLICATION_JSON): Reply {
        val reply = try {
            val uri = URI.create(url)
            val spec = if (body == null) web.get().uri(uri).headers(headers) else web.post().uri(uri).headers(headers).contentType(type).bodyValue(body)
            spec.exchangeToMono { r -> r.bodyToMono(String::class.java).defaultIfEmpty("").map { Reply(r.statusCode().value(), parse(it)) } }.timeout(timeout).awaitSingle()
        } catch (_: WebClientRequestException) {
            throw failure("unreachable")
        } catch (_: TimeoutException) {
            throw failure("timeout")
        }
        if (reply.status >= 500) throw failure("http ${reply.status}")
        return reply
    }

    fun failure(reason: String) = ProviderException("$gateway: $reason").also { log.warn("{} request failed: {}", gateway, reason) }
}

internal fun parse(body: String): JsonObject = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
internal fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
internal fun JsonObject.list(k: String): List<JsonObject> = (this[k] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
internal fun sameText(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
