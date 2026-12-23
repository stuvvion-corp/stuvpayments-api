package org.stuvvion.stuvpayments.webhooks.adapter

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.webhooks.application.WebhookService
import org.stuvvion.stuvpayments.webhooks.domain.WebhookDelivery

class WebhookRequest(val url: String)
/** [url] null: sin configurar. [secret] solo aparece al crearlo. */
data class WebhookResponse(val url: String?, val secret: String? = null)
/** [pending]: se volverá a intentar. [lastStatus] 0: no hubo respuesta. */
data class DeliveryResponse(val id: UUID, val type: String, val obligationId: UUID?, val createdAt: Instant, val attempts: Int, val lastStatus: Int?, val deliveredAt: Instant?, val pending: Boolean)

@RestController
@RequestMapping("/api/v1/webhook")
class WebhookController(private val webhooks: WebhookService) {
    @GetMapping
    suspend fun current(auth: Authentication): WebhookResponse = WebhookResponse(webhooks.current(auth.owner())?.url)

    @PutMapping
    suspend fun save(auth: Authentication, @RequestBody b: WebhookRequest): WebhookResponse = webhooks.save(auth.owner(), b.url, auth.name).let { WebhookResponse(it.webhook.url, it.secret) }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun remove(auth: Authentication) = webhooks.remove(auth.owner(), auth.name)

    @PostMapping("/test")
    @ResponseStatus(HttpStatus.ACCEPTED)
    suspend fun test(auth: Authentication) = webhooks.test(auth.owner())

    @GetMapping("/deliveries")
    suspend fun deliveries(auth: Authentication, @RequestParam(defaultValue = "50") limit: Int): List<DeliveryResponse> = webhooks.deliveries(auth.owner(), limit).map { it.view() }

    @PostMapping("/deliveries/{id}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    suspend fun retry(auth: Authentication, @PathVariable id: UUID) = webhooks.retry(auth.owner(), id)

    private fun WebhookDelivery.view() = DeliveryResponse(id, type, obligationId, createdAt, attempts, lastStatus, deliveredAt, nextAttemptAt != null)
}

class WebhookScheduler(private val webhooks: WebhookService) {
    @Scheduled(initialDelayString = "PT15S", fixedDelayString = "PT10S")
    fun run() = runBlocking { webhooks.processDue() }
}
