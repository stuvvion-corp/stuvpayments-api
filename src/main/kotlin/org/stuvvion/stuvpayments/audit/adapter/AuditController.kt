package org.stuvvion.stuvpayments.audit.adapter

import java.util.UUID
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.reactor.mono
import org.springframework.core.Ordered
import org.springframework.http.HttpMethod
import org.springframework.http.ResponseEntity
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.ReactiveSecurityContextHolder
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import org.stuvvion.stuvpayments.audit.application.AuditService
import org.stuvvion.stuvpayments.shared.adapter.Csv
import org.stuvvion.stuvpayments.shared.adapter.email
import org.stuvvion.stuvpayments.shared.adapter.isOwner
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import reactor.core.publisher.Mono

data class AuditEventResponse(val id: Long, val at: Instant, val actor: String, val email: String?, val ip: String, val action: String, val target: String, val status: Int)

@RestController
class AuditController(private val audit: AuditService) {
    /** De lo más reciente a lo más antiguo. [before]: id de la última fila recibida. */
    @GetMapping("/api/v1/audit")
    suspend fun page(auth: Authentication, @RequestParam(required = false) before: Long?, @RequestParam(defaultValue = "50") limit: Int): List<AuditEventResponse> =
        audit.page(auth.organizationId(), auth.name, auth.isOwner(), before, limit).map { AuditEventResponse(it.id, it.at, it.actor, it.email, it.ip, it.action, it.target, it.status) }

    @GetMapping("/api/v1/reports/audit.csv")
    suspend fun export(auth: Authentication, @RequestParam from: LocalDate, @RequestParam to: LocalDate): ResponseEntity<Flow<String>> {
        val events = audit.export(auth.organizationId(), auth.name, auth.isOwner(), from, to)
        return Csv.file("bitacora-$from-$to.csv", listOf("numero", "fecha", "usuario", "correo", "ip", "accion", "direccion", "respuesta"),
            events.map { listOf(it.id, it.at, it.actor, it.email, it.ip, it.action, it.target, it.status) })
    }
}

/**
 * Anota cada cambio y cada descarga de reportes, también los rechazados. Se guarda antes de responder: si no se puede guardar, la persona recibe un error.
 * No está en la misma transacción que el cambio, que ya pudo quedar hecho.
 */
class AuditFilter(private val audit: AuditService) : WebFilter, Ordered {
    /** Antes que el filtro de horarios, para anotar también lo que ese rechaza. */
    override fun getOrder() = Ordered.LOWEST_PRECEDENCE - 10

    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        if (!applies(exchange.request)) return chain.filter(exchange)
        return ReactiveSecurityContextHolder.getContext().mapNotNull<Authentication> { it.authentication }
            .doOnNext { auth -> exchange.response.beforeCommit { mono { record(auth, exchange) }.then() } }
            .then(chain.filter(exchange))
    }

    private val SERVICE_ORG = Regex("^/api/v1/service/organizations/([0-9a-fA-F-]{36})/")

    private fun applies(r: ServerHttpRequest): Boolean = r.path.value().let { p -> p.startsWith("/api/") && (r.method !in READS || p.startsWith("/api/v1/reports/")) }

    private suspend fun record(auth: Authentication, exchange: ServerWebExchange) {
        val r = exchange.request
        val path = r.path.value()
        audit.record(
            // Otro producto (cuenta de servicio): la organización va en la ruta.
            SERVICE_ORG.find(path)?.let { UUID.fromString(it.groupValues[1]) } ?: auth.organizationId(), auth.name, auth.email(), r.remoteAddress?.hostString.orEmpty(), "${r.method} ${path.replace(ID, "{id}")}",
            path + r.uri.rawQuery?.let { "?$it" }.orEmpty(), exchange.response.statusCode?.value() ?: 200,
        )
    }

    private companion object {
        val READS = setOf(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS)
        val ID = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    }
}
