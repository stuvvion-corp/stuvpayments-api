package org.stuvvion.stuvpayments.access.adapter

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.reactor.mono
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.ReactiveSecurityContextHolder
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import org.stuvvion.stuvpayments.access.application.ApiKeyService
import org.stuvvion.stuvpayments.access.domain.ApiKey
import org.stuvvion.stuvpayments.shared.adapter.ApiKeyAuthentication
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.shared.adapter.refuse
import reactor.core.publisher.Mono

class ApiKeyRequest(val name: String, val canRecordPayments: Boolean = false)
/** [secret] solo aparece al crearla. */
data class ApiKeyResponse(val id: UUID, val name: String, val prefix: String, val createdAt: Instant, val revokedAt: Instant?, val canRecordPayments: Boolean, val secret: String? = null)

@RestController
@RequestMapping("/api/v1/api-keys")
class ApiKeyController(private val keys: ApiKeyService) {
    @GetMapping
    suspend fun all(auth: Authentication): List<ApiKeyResponse> = keys.all(auth.owner()).map { it.view(null) }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun create(auth: Authentication, @RequestBody body: ApiKeyRequest): ApiKeyResponse = keys.create(auth.owner(), body.name, body.canRecordPayments, auth.name).let { it.key.view(it.secret) }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun revoke(auth: Authentication, @PathVariable id: UUID) = keys.revoke(auth.owner(), id)

    private fun ApiKey.view(secret: String?) = ApiKeyResponse(id, name, prefix, createdAt, revokedAt, canRecordPayments, secret)
}

/** Identifica con la cabecera `X-Api-Key`. Se añade a la cadena de seguridad, no es un filtro global. */
class ApiKeyFilter(private val keys: ApiKeyService) : WebFilter {
    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        val secret = exchange.request.headers.getFirst("X-Api-Key") ?: return chain.filter(exchange)
        return mono { keys.authenticate(secret)?.let { ApiKeyAuthentication(it.organizationId, it.name, it.canRecordPayments) } }
            .map { chain.filter(exchange).contextWrite(ReactiveSecurityContextHolder.withAuthentication(it)) }
            .defaultIfEmpty(Mono.defer { exchange.refuse(HttpStatus.UNAUTHORIZED, "invalid_api_key", "API key is not valid") })
            .flatMap { it }
    }
}
