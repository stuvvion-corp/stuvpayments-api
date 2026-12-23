package org.stuvvion.stuvpayments.shared.adapter

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.springframework.http.MediaType
import org.springframework.web.reactive.function.BodyInserters
import org.springframework.web.reactive.function.client.WebClient

/**
 * Tokens de Management de la cuenta de servicio de la app, y para actuar en nombre de una organización sin una persona conectada (esto
 * último necesita el scope `organization-tokens:issue`). Contrato: docs/SERVICE_ACCOUNTS.md de Management.
 */
class ManagementTokens(private val web: WebClient, private val url: String, private val clientId: String, private val secret: String, private val clock: Clock) {
    private class Token(val value: String, val until: Instant)

    val configured get() = url.isNotBlank() && clientId.isNotBlank() && secret.isNotBlank()
    @Volatile private var service: Token? = null
    private val organizations = ConcurrentHashMap<UUID, Token>()

    /** @throws ManagementUnavailable */
    suspend fun forOrganization(id: UUID): String {
        organizations[id]?.takeIf(::valid)?.let { return it.value }
        val service = own()
        return read(
            web.post().uri("$url/api/v1/service/organization-tokens").headers { it.setBearerAuth(service) }.contentType(MediaType.APPLICATION_JSON).bodyValue("""{"organizationId":"$id"}"""),
        ).also { organizations[id] = it }.value
    }

    /** Token de la propia cuenta de servicio. @throws ManagementUnavailable */
    suspend fun own(): String = (service?.takeIf(::valid) ?: read(
        web.post().uri("$url/api/v1/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(BodyInserters.fromFormData("grant_type", "client_credentials").with("client_id", clientId).with("client_secret", secret)),
    ).also { service = it }).value

    private fun valid(t: Token) = clock.instant().isBefore(t.until)

    private suspend fun read(request: WebClient.RequestHeadersSpec<*>): Token {
        val (status, body) = try {
            request.exchangeToMono { r -> r.bodyToMono(String::class.java).defaultIfEmpty("").map { r.statusCode().value() to it } }.timeout(Duration.ofSeconds(10)).awaitSingle()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            throw ManagementUnavailable("management_unreachable")
        }
        val json = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val token = json?.get("access_token")?.jsonPrimitive?.contentOrNull
        if (status != 200 || token == null) throw ManagementUnavailable("management_http_$status")
        val seconds = json["expires_in"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0
        return Token(token, clock.instant().plusSeconds(seconds - MARGIN_SECONDS))
    }

    private companion object { const val MARGIN_SECONDS = 30L }
}

class ManagementUnavailable(message: String) : RuntimeException(message)
