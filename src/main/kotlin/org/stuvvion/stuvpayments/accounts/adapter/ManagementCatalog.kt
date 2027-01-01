package org.stuvvion.stuvpayments.accounts.adapter

import java.time.Duration
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.slf4j.LoggerFactory
import org.springframework.web.reactive.function.client.WebClient
import org.stuvvion.stuvpayments.shared.adapter.ManagementTokens

/** Catálogo de conectores que administra STUVVION en Manager. */
class ManagementCatalog(private val web: WebClient, private val url: String, private val tokens: ManagementTokens) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Claves que la organización puede usar, o null si no se sabe (sin cuenta de servicio, Management caído o sin este servicio todavía):
     * entonces se ofrecen todas, para que una caída no deje a nadie sin configurar su pasarela.
     */
    suspend fun allowed(organizationId: UUID): Set<String>? {
        if (!tokens.configured) return null
        return try {
            val token = tokens.own()
            val (status, body) = web.get().uri("$url/api/v1/organizations/$organizationId/integrations").headers { it.setBearerAuth(token) }
                .exchangeToMono { r -> r.bodyToMono(String::class.java).defaultIfEmpty("").map { r.statusCode().value() to it } }.timeout(Duration.ofSeconds(5)).awaitSingle()
            check(status == 200) { "management_http_$status" }
            (Json.parseToJsonElement(body) as JsonArray).map { it as JsonObject }
                .filter { (it["eligible"] as? JsonPrimitive)?.contentOrNull == "true" }
                .mapNotNull { ((it["integration"] as? JsonObject)?.get("key") as? JsonPrimitive)?.contentOrNull }.toSet()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("connector catalog not read: {}", e.message?.take(200))
            null
        }
    }
}
