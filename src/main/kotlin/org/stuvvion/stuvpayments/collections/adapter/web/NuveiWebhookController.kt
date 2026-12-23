package org.stuvvion.stuvpayments.collections.adapter.web

import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.collections.application.PaymentService

/**
 * Avisos de Nuvei. Sin sesión: la autenticidad la da la firma. Nunca se registra el cuerpo.
 * Códigos que define Paymentez: 200 recibido, 203 firma inválida; cualquier otro por debajo de 500 se reintenta durante 48 h. Un 5xx cancela los reintentos.
 */
@RestController
class NuveiWebhookController(private val payments: PaymentService) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostMapping("/webhooks/nuvei/{accountId}")
    suspend fun receive(@PathVariable accountId: UUID, @RequestBody(required = false) body: String?): ResponseEntity<Void> {
        val status = try {
            if (payments.receive(accountId, body.orEmpty())) HttpStatus.OK
            else HttpStatus.NON_AUTHORITATIVE_INFORMATION.also { log.warn("nuvei notice rejected account={}", accountId) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log.error("nuvei notice failed account={} error={}", accountId, e.javaClass.simpleName)
            HttpStatus.CONFLICT
        }
        return ResponseEntity.status(status).build()
    }
}
