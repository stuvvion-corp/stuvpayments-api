package org.stuvvion.stuvpayments.webhooks.domain

import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

data class Webhook(val organizationId: UUID, val url: String, val secretCipher: String, val active: Boolean, val updatedBy: String, val updatedAt: Instant)

data class WebhookDelivery(
    val id: UUID, val organizationId: UUID, val obligationId: UUID?, val type: String, val payload: String, val createdAt: Instant, val attempts: Int = 0, val lastStatus: Int? = null,
    val deliveredAt: Instant? = null, val nextAttemptAt: Instant? = createdAt,
) {
    fun after(status: Int, now: Instant): WebhookDelivery {
        val done = status in 200..299
        val wait = WAITS.getOrNull(attempts)
        return copy(attempts = attempts + 1, lastStatus = status, deliveredAt = if (done) now else null, nextAttemptAt = if (done || wait == null) null else now.plus(wait))
    }

    /** Unos tres días en total. */
    private companion object { val WAITS: List<Duration> = listOf(1L, 5L, 30L, 120L, 360L, 720L, 1440L, 1440L).map(Duration::ofMinutes) }
}

object WebhookRules {
    /** Solo https a un nombre público. La dirección a la que resuelve se comprueba en cada envío. */
    fun url(raw: String, allowLocal: Boolean): String {
        val text = raw.trim()
        val u = runCatching { URI(text) }.getOrNull()
        val host = u?.host?.lowercase()
        val ok = host != null && text.length <= 500 && u.userInfo == null && u.fragment == null &&
            (allowLocal || u.scheme == "https" && u.port in setOf(-1, 443) && PUBLIC_NAME.matches(host) && host.substringAfterLast('.') !in setOf("local", "internal", "localhost"))
        if (!ok) throw InvalidInputException("url must be https://host/path")
        return text
    }

    /** `t=<segundos>,v1=<hex de HMAC-SHA256(secreto, "<t>.<cuerpo>")>`. Mismo formato que Facturación. */
    fun signature(secret: String, epochSeconds: Long, body: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
        return "t=$epochSeconds,v1=" + mac.doFinal("$epochSeconds.$body".toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /** Un nombre con dominio terminado en letras: excluye direcciones IP. */
    private val PUBLIC_NAME = Regex("^([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z][a-z0-9-]*[a-z0-9]$")
}
