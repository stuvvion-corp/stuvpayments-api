package org.stuvvion.stuvpayments.webhooks.application

import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import org.stuvvion.stuvpayments.collections.api.PaidReceivable
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.collections.api.ReceivableListener
import org.stuvvion.stuvpayments.shared.application.SecretCipher
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException
import org.stuvvion.stuvpayments.webhooks.domain.Webhook
import org.stuvvion.stuvpayments.webhooks.domain.WebhookDelivery
import org.stuvvion.stuvpayments.webhooks.domain.WebhookRules

interface WebhookRepository {
    suspend fun find(organizationId: UUID): Webhook?
    suspend fun save(w: Webhook)
    suspend fun insert(d: WebhookDelivery)
    /** Toma el siguiente envío que toca y lo aparta hasta [until], para que otro servidor no lo haga a la vez. */
    suspend fun claimDue(now: Instant, until: Instant): WebhookDelivery?
    suspend fun update(d: WebhookDelivery)
    suspend fun deliveries(organizationId: UUID, limit: Int): List<WebhookDelivery>
    /** false si no existe o ya está en espera. */
    suspend fun retry(organizationId: UUID, id: UUID, at: Instant): Boolean
    suspend fun erase(obligationId: UUID)
}

interface WebhookSender {
    /** Código HTTP de la respuesta, o 0 si no hubo. */
    suspend fun post(url: String, headers: Map<String, String>, body: String): Int
}

/** [secret] solo al crearlo. */
class SavedWebhook(val webhook: Webhook, val secret: String?)

/** Anota los avisos de pagos y devoluciones. Lo llaman los cobros. */
class WebhookQueue(private val repo: WebhookRepository) : ReceivableListener, PersonalDataHolder {
    override suspend fun paid(payment: PaidReceivable) = insert("charge.paid", payment)
    override suspend fun refunded(payment: PaidReceivable) = insert("charge.refunded", payment)

    /** La referencia la escribe la organización y puede ser una cédula. */
    override suspend fun erase(obligationId: UUID, complete: Boolean) { if (complete) repo.erase(obligationId) }

    private suspend fun insert(type: String, p: PaidReceivable) {
        if (repo.find(p.organizationId)?.active != true) return
        repo.insert(WebhookService.delivery(p.organizationId, p.obligationId, type, p.at) {
            put("obligationId", p.obligationId.toString()); put("reference", p.reference); put("paymentId", p.paymentId.toString()); put("amountCents", p.amountCents); put("channel", p.channel)
        })
    }
}

/** Avisa al sistema de la organización. Un aviso puede llegar más de una vez: su `id` permite reconocerlo. */
class WebhookService(private val repo: WebhookRepository, private val sender: WebhookSender, private val cipher: SecretCipher, private val clock: Clock, private val allowLocal: Boolean) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val random = SecureRandom()
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    suspend fun current(organizationId: UUID): Webhook? = repo.find(organizationId)?.takeIf { it.active }

    /** Cambiar la dirección conserva el secreto. Para cambiarlo: retirar el aviso y crearlo otra vez. */
    suspend fun save(organizationId: UUID, url: String, by: String): SavedWebhook {
        val clean = WebhookRules.url(url, allowLocal)
        val existing = current(organizationId)
        val secret = if (existing == null) "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes)) else null
        val w = Webhook(organizationId, clean, secret?.let { cipher.encrypt(it, context(organizationId)) } ?: existing!!.secretCipher, true, by, now())
        repo.save(w)
        return SavedWebhook(w, secret)
    }

    suspend fun remove(organizationId: UUID, by: String) { repo.save((current(organizationId) ?: throw NotFoundException("webhook")).copy(active = false, updatedBy = by, updatedAt = now())) }

    /** Deja en cola un aviso de prueba. */
    suspend fun test(organizationId: UUID) {
        current(organizationId) ?: throw NotFoundException("webhook")
        repo.insert(delivery(organizationId, null, "test", now()) {})
    }

    suspend fun deliveries(organizationId: UUID, limit: Int): List<WebhookDelivery> = repo.deliveries(organizationId, limit.coerceIn(1, 200))

    suspend fun retry(organizationId: UUID, id: UUID) {
        current(organizationId) ?: throw NotFoundException("webhook")
        if (!repo.retry(organizationId, id, now())) throw ConflictException("this delivery cannot be sent again")
    }

    suspend fun processDue() {
        repeat(MAX_PER_RUN) {
            val d = now().let { repo.claimDue(it, it.plus(LEASE)) } ?: return
            try {
                val w = current(d.organizationId)
                if (w == null) repo.update(d.copy(nextAttemptAt = null)) else repo.update(d.after(send(w, d), now()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("webhook delivery {} failed: {}", d.id, e.javaClass.simpleName)
            }
        }
    }

    private suspend fun send(w: Webhook, d: WebhookDelivery): Int {
        val secret = cipher.decrypt(w.secretCipher, context(w.organizationId))
        return sender.post(w.url, mapOf("Stuvpayments-Signature" to WebhookRules.signature(secret, clock.instant().epochSecond, d.payload), "Stuvpayments-Event-Id" to d.id.toString()), d.payload)
    }

    private fun context(organizationId: UUID) = "webhook:$organizationId"

    companion object {
        private val LEASE: Duration = Duration.ofMinutes(1)
        private const val MAX_PER_RUN = 500

        internal fun delivery(organizationId: UUID, obligationId: UUID?, type: String, at: Instant, data: JsonObjectBuilder.() -> Unit): WebhookDelivery {
            val id = UUID.randomUUID()
            return WebhookDelivery(id, organizationId, obligationId, type, buildJsonObject { put("id", id.toString()); put("type", type); put("createdAt", at.toString()); putJsonObject("data", data) }.toString(), at)
        }
    }
}
