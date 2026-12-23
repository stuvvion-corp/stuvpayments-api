package org.stuvvion.stuvpayments.reminders.adapter

import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.reactor.awaitSingle
import org.slf4j.LoggerFactory
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientRequestException
import org.stuvvion.stuvpayments.reminders.application.Mail
import org.stuvvion.stuvpayments.reminders.application.MailSender
import org.stuvvion.stuvpayments.shared.domain.ProviderException

/** API de Resend, con la misma clave y el mismo remitente que Management y Facturación. No registra texto ni destinatario. Contrato: https://resend.com/docs/api-reference/emails/send-email */
class ResendMailSender(private val web: WebClient, private val url: String, private val apiKey: String, from: String) : MailSender {
    private val log = LoggerFactory.getLogger(javaClass)
    // Acepta "correo" o "Nombre <correo>": el nombre visible será el del comercio.
    private val address = from.substringAfter('<').substringBefore('>').trim()
    override val configured get() = apiKey.isNotBlank() && address.isNotBlank()

    override suspend fun send(key: UUID, mail: Mail) {
        val name = mail.fromName.filterNot { it.isISOControl() || it in "\"<>\\" }.trim()
        val body = buildMap<String, Any> {
            put("from", if (name.isEmpty()) address else "\"$name\" <$address>"); put("to", listOf(mail.to)); put("subject", mail.subject); put("text", mail.text)
            mail.replyTo?.let { put("reply_to", it) }
        }
        val status = try {
            web.post().uri("$url/emails").headers { it.setBearerAuth(apiKey); it.set("Idempotency-Key", key.toString()) }.bodyValue(body)
                .exchangeToMono { r -> r.releaseBody().thenReturn(r.statusCode().value()) }.timeout(Duration.ofSeconds(20)).awaitSingle()
        } catch (_: WebClientRequestException) { 0 } catch (_: TimeoutException) { 0 }
        if (status !in 200..299) {
            log.warn("resend failed: http {}", status)
            throw ProviderException("email failed")
        }
    }
}
