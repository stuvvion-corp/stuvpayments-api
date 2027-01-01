package org.stuvvion.stuvpayments.collections.adapter.web

import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.collections.application.PaymentService

/**
 * Avisos de las pasarelas. Sin sesión: la autenticidad la da la firma de cada una. Nunca se registra el cuerpo.
 * Nuvei (códigos de Paymentez): 200 recibido, 203 firma inválida; cualquier otro por debajo de 500 se reintenta durante 48 h; un 5xx cancela los reintentos.
 * Las demás reintentan cualquier respuesta que no sea 2xx, así que una firma inválida se contesta 401.
 */
@RestController
class GatewayWebhookController(private val payments: PaymentService) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostMapping("/webhooks/{provider}/{accountId}")
    suspend fun receive(
        @PathVariable provider: String, @PathVariable accountId: UUID, @RequestBody(required = false) body: String?, @RequestHeader headers: HttpHeaders,
    ): ResponseEntity<Void> {
        val status = try {
            val sent = headers.headerNames().associate { it.lowercase() to headers.getFirst(it).orEmpty() }
            if (payments.receive(accountId, body.orEmpty(), provider, sent)) HttpStatus.OK
            else (if (provider == "nuvei") HttpStatus.NON_AUTHORITATIVE_INFORMATION else HttpStatus.UNAUTHORIZED).also { log.warn("gateway notice rejected account={}", accountId) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            log.error("gateway notice failed account={} error={}", accountId, e.javaClass.simpleName)
            HttpStatus.CONFLICT
        }
        return ResponseEntity.status(status).build()
    }
}
