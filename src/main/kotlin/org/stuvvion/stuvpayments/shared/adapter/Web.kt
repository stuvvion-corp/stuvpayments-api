package org.stuvvion.stuvpayments.shared.adapter

import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.bind.support.WebExchangeBindException
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.server.ServerWebExchange
import org.stuvvion.stuvpayments.shared.domain.AiUnavailableException
import org.stuvvion.stuvpayments.shared.domain.CollectException
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.ForbiddenOperationException
import org.stuvvion.stuvpayments.shared.domain.InsufficientTokensException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException
import org.stuvvion.stuvpayments.shared.domain.ProviderException
import reactor.core.publisher.Mono

data class ErrorResponse(val code: String, val message: String)

/** Los errores inesperados devuelven un mensaje genérico y se registran solo por tipo. */
@RestControllerAdvice
class ApiExceptionHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    private fun reply(status: HttpStatusCode, code: String, message: String?) = ResponseEntity.status(status).body(ErrorResponse(code, message ?: code))

    @ExceptionHandler(CollectException::class)
    fun business(e: CollectException) = when (e) {
        is NotFoundException -> reply(HttpStatus.NOT_FOUND, "not_found", e.message)
        is ConflictException -> reply(HttpStatus.CONFLICT, "conflict", e.message)
        is InvalidInputException -> reply(HttpStatus.BAD_REQUEST, "invalid_input", e.message)
        is ForbiddenOperationException -> reply(HttpStatus.FORBIDDEN, "forbidden", e.message)
        is InsufficientTokensException -> reply(HttpStatus.PAYMENT_REQUIRED, "insufficient_tokens", e.message)
        is AiUnavailableException -> reply(HttpStatus.BAD_GATEWAY, "ai_unavailable", "the AI model is not available")
        is ProviderException -> reply(HttpStatus.BAD_GATEWAY, "provider_unavailable", "payment provider is not available")
    }

    @ExceptionHandler(WebExchangeBindException::class)
    fun fields(e: WebExchangeBindException) = reply(HttpStatus.BAD_REQUEST, "invalid_input", e.fieldErrors.joinToString("; ") { "${it.field}: ${it.defaultMessage}" })

    @ExceptionHandler(ResponseStatusException::class)
    fun http(e: ResponseStatusException) = reply(e.statusCode, HttpStatus.resolve(e.statusCode.value())?.name?.lowercase() ?: "http_error", "request failed")

    @ExceptionHandler(Exception::class)
    fun other(e: Exception): ResponseEntity<ErrorResponse> {
        log.error("unhandled {}", e.javaClass.name)
        return reply(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error", "unexpected error")
    }
}

/** Organización de la petición: siempre del token de Management o de la clave de API, nunca del cuerpo ni de la URL. */
fun Authentication.organizationId(): UUID =
    (this as? ApiKeyAuthentication)?.organizationId ?: (this as? JwtAuthenticationToken)?.token?.getClaimAsString("org_id")?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        ?: throw ForbiddenOperationException("token has no organization")

/** Correo del usuario, si el token lo trae. */
fun Authentication.email(): String? = (this as? JwtAuthenticationToken)?.token?.getClaimAsString("email")

/** Rol dentro de la organización. Los demás miembros son operadores. */
fun Authentication.isOwner(): Boolean = (this as? JwtAuthenticationToken)?.token?.getClaimAsString("role") == "OWNER"

/** La administración exige el rol OWNER de la organización. Devuelve la organización. */
fun Authentication.owner(): UUID {
    if (!isOwner()) throw ForbiddenOperationException("owner role required")
    return organizationId()
}

/** Respuesta de error desde un filtro, donde no llega [ApiExceptionHandler]. */
fun ServerWebExchange.refuse(status: HttpStatus, code: String, message: String): Mono<Void> {
    response.statusCode = status
    response.headers.contentType = MediaType.APPLICATION_JSON
    return response.writeWith(Mono.just(response.bufferFactory().wrap("""{"code":"$code","message":"$message"}""".toByteArray())))
}
