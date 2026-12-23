package org.stuvvion.stuvpayments.ai.adapter

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.reactor.awaitSingle
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.web.reactive.function.client.WebClient
import org.stuvvion.stuvpayments.ai.application.AiPlan
import org.stuvvion.stuvpayments.ai.application.TokenService
import org.stuvvion.stuvpayments.ai.application.UsageSink
import org.stuvvion.stuvpayments.ai.domain.AiUsage
import org.stuvvion.stuvpayments.shared.adapter.ManagementTokens
import org.stuvvion.stuvpayments.shared.domain.AiUnavailableException

/**
 * Plan y consumo en Management, con la cuenta de servicio de la app (`appKey=stuvpayments`, scopes `entitlements:read usage:write`).
 * El plan se guarda [TTL]; si Management no responde se usa el último hasta [STALE], y después la IA no responde.
 */
class ManagementAiPlan(private val web: WebClient, private val url: String, private val tokens: ManagementTokens, private val clock: Clock) : AiPlan, UsageSink {
    private class Cached(val limit: Long, val at: Instant)
    private val cache = ConcurrentHashMap<UUID, Cached>()
    private val log = LoggerFactory.getLogger(javaClass)

    override val configured get() = tokens.configured

    override suspend fun monthlyTokens(organizationId: UUID): Long {
        if (!configured) return 0
        val now = clock.instant()
        val hit = cache[organizationId]
        if (hit != null && Duration.between(hit.at, now) <= TTL) return hit.limit
        return try {
            // Sin IA no se guarda: quien acaba de contratar un plan la usa enseguida.
            fetch(organizationId).also { if (it > 0) cache[organizationId] = Cached(it, now) else cache.remove(organizationId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("AI plan of {} could not be read: {}", organizationId, e.message?.take(200))
            hit?.takeIf { Duration.between(it.at, now) <= STALE }?.limit ?: throw AiUnavailableException("the plan cannot be checked right now")
        }
    }

    /** 404: la organización no tiene suscripción a esta app. Solo cuentan las activas o de prueba: sin pago no hay IA. */
    private suspend fun fetch(organizationId: UUID): Long {
        val token = tokens.own()
        val (status, body) = web.get().uri("$url/api/v1/organizations/$organizationId/entitlements?appKey=$APP").headers { it.setBearerAuth(token) }
            .exchangeToMono { r -> r.bodyToMono(String::class.java).defaultIfEmpty("").map { r.statusCode().value() to it } }.timeout(TIMEOUT).awaitSingle()
        if (status == 404) return 0
        check(status == 200) { "management_http_$status" }
        val json = Json.parseToJsonElement(body) as JsonObject
        if (json["status"]?.jsonPrimitive?.contentOrNull !in ACTIVE) return 0
        val grant = (json["grants"] as? JsonArray).orEmpty().map { it as JsonObject }.find { it["key"]?.jsonPrimitive?.contentOrNull == LIMIT }
        return grant?.get("intValue")?.jsonPrimitive?.contentOrNull?.toLong() ?: 0
    }

    override suspend fun report(usage: List<AiUsage>): List<UUID> {
        val events = buildJsonObject {
            putJsonArray("events") {
                usage.forEach {
                    addJsonObject {
                        put("eventId", it.id.toString()); put("organizationId", it.organizationId.toString()); put("appKey", APP); put("metric", "ai.tokens")
                        put("quantity", it.tokens); put("unit", "tokens"); put("occurredAt", it.at.toString())
                    }
                }
            }
        }
        val token = tokens.own()
        val (status, body) = web.post().uri("$url/api/v1/usage/events").headers { it.setBearerAuth(token) }.contentType(MediaType.APPLICATION_JSON).bodyValue(events.toString())
            .exchangeToMono { r -> r.bodyToMono(String::class.java).defaultIfEmpty("").map { r.statusCode().value() to it } }.timeout(TIMEOUT).awaitSingle()
        check(status == 200) { "management_http_$status" }
        val rejected = ((Json.parseToJsonElement(body) as JsonObject)["rejected"] as? JsonArray).orEmpty().map { it as JsonObject }
            .associate { it["eventId"]?.jsonPrimitive?.contentOrNull to it["code"]?.jsonPrimitive?.contentOrNull }
        rejected.entries.take(5).forEach { log.error("AI usage {} rejected by Management: {}", it.key, it.value) }
        // Un rechazo por configuración (app o métrica sin registrar) se reintenta; los demás no cambiarían.
        return usage.map { it.id }.filterNot { rejected[it.toString()] in RETRY }
    }

    private companion object {
        const val APP = "stuvpayments"
        const val LIMIT = "ai.tokens.monthly"
        val ACTIVE = setOf("TRIAL", "ACTIVE")
        val RETRY = setOf("UNKNOWN_SCOPE", "UNKNOWN_METRIC")
        val TTL: Duration = Duration.ofMinutes(1)
        val STALE: Duration = Duration.ofMinutes(15)
        val TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}

class UsageScheduler(private val tokens: TokenService) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    fun report() = runBlocking {
        try { tokens.reportUsage() } catch (e: Exception) { log.warn("AI usage not reported: {}", e.message?.take(200)) }
    }
}
