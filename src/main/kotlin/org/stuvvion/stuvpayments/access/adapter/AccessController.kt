package org.stuvvion.stuvpayments.access.adapter

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.ReactiveSecurityContextHolder
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import kotlinx.coroutines.reactor.mono
import org.stuvvion.stuvpayments.access.application.AccessService
import org.stuvvion.stuvpayments.access.domain.AccessSchedule
import org.stuvvion.stuvpayments.access.domain.AccessWindow
import org.stuvvion.stuvpayments.shared.adapter.isOwner
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import reactor.core.publisher.Mono

/** [day]: 1 lunes a 7 domingo. Horas "HH:mm". */
data class WindowBody(val day: Int, val from: LocalTime, val to: LocalTime)
/** [userId] null: regla general. [windows] vacío: sin acceso. */
class ScheduleRequest(val userId: String?, val timeZone: String = "America/Guayaquil", val windows: List<WindowBody>)
data class ScheduleResponse(val userId: String?, val timeZone: String, val windows: List<WindowBody>, val updatedBy: String, val updatedAt: Instant)
/** [schedule] null: sin restricción. */
data class MyAccessResponse(val allowedNow: Boolean, val schedule: ScheduleResponse?)

@RestController
@RequestMapping("/api/v1/access")
class AccessController(private val access: AccessService) {

    /** Disponible también fuera de horario, para poder explicar cuándo se puede entrar. */
    @GetMapping("/me")
    suspend fun me(auth: Authentication): MyAccessResponse {
        val org = auth.organizationId()
        if (auth.isOwner()) return MyAccessResponse(true, null)
        return MyAccessResponse(access.allowed(org, auth.name), access.effective(org, auth.name)?.view())
    }

    @GetMapping("/schedules")
    suspend fun all(auth: Authentication): List<ScheduleResponse> = access.all(auth.owner()).map { it.view() }

    @PutMapping("/schedules")
    suspend fun save(auth: Authentication, @RequestBody body: ScheduleRequest): ScheduleResponse {
        val windows = body.windows.map { AccessWindow(runCatching { DayOfWeek.of(it.day) }.getOrNull() ?: throw invalidDay(), it.from, it.to) }
        return access.save(auth.owner(), body.userId, body.timeZone, windows, auth.name).view()
    }

    /** Sin [userId] retira la regla general. */
    @DeleteMapping("/schedules")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun remove(auth: Authentication, @RequestParam(required = false) userId: String?) = access.remove(auth.owner(), userId, auth.name)

    private fun invalidDay() = InvalidInputException("day must be 1-7")
    private fun AccessSchedule.view() = ScheduleResponse(userId, zone.id, windows.map { WindowBody(it.day.value, it.from, it.to) }, updatedBy, updatedAt)
}

/** Se evalúa en cada petición, no solo al entrar: al terminar el horario la sesión deja de servir. */
class AccessScheduleFilter(private val access: AccessService) : WebFilter {
    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        if (!applies(exchange.request)) return chain.filter(exchange)
        return ReactiveSecurityContextHolder.getContext().mapNotNull<Authentication> { it.authentication }
            .flatMap { auth -> if (auth.isOwner()) Mono.just(true) else mono { access.allowed(auth.organizationId(), auth.name) } }
            .defaultIfEmpty(true)
            .flatMap { allowed -> if (allowed) chain.filter(exchange) else refuse(exchange) }
    }

    private fun applies(request: ServerHttpRequest): Boolean = request.path.value().let { it.startsWith("/api/") && it != "/api/v1/access/me" }

    private fun refuse(exchange: ServerWebExchange): Mono<Void> {
        val body = """{"code":"outside_schedule","message":"access is not allowed at this time"}""".toByteArray()
        exchange.response.statusCode = HttpStatus.FORBIDDEN
        exchange.response.headers.contentType = MediaType.APPLICATION_JSON
        return exchange.response.writeWith(Mono.just(exchange.response.bufferFactory().wrap(body)))
    }
}
