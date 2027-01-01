package org.stuvvion.stuvpayments.access.adapter

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.ReactiveSecurityContextHolder
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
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
import org.stuvvion.stuvpayments.access.domain.MemberMark
import org.stuvvion.stuvpayments.shared.adapter.ApiKeyAuthentication
import org.stuvvion.stuvpayments.shared.adapter.isOwner
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.shared.adapter.refuse
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import reactor.core.publisher.Mono

/** [day]: 1 lunes a 7 domingo. Horas "HH:mm". */
data class WindowBody(val day: Int, val from: LocalTime, val to: LocalTime)
/** [userId] null: regla general. [windows] vacío: sin acceso. */
class ScheduleRequest(val userId: String?, val timeZone: String = "America/Guayaquil", val windows: List<WindowBody>)
data class ScheduleResponse(val userId: String?, val timeZone: String, val windows: List<WindowBody>, val updatedBy: String, val updatedAt: Instant)
/** [schedule] null: sin restricción. */
data class MyAccessResponse(val allowedNow: Boolean, val schedule: ScheduleResponse?, val readOnly: Boolean = false, val canRecordPayments: Boolean = false)
class ReadOnlyRequest(val readOnly: Boolean)
class CashierRequest(val allowed: Boolean)

@RestController
@RequestMapping("/api/v1/access")
class AccessController(private val access: AccessService) {

    /** Disponible también fuera de horario, para poder explicar cuándo se puede entrar. */
    @GetMapping("/me")
    suspend fun me(auth: Authentication): MyAccessResponse {
        val org = auth.organizationId()
        if (auth.isOwner()) return MyAccessResponse(true, null, canRecordPayments = true)
        return MyAccessResponse(access.allowed(org, auth.name), access.effective(org, auth.name)?.view(), access.readOnly(org, auth.name), access.has(org, auth.name, MemberMark.CASHIER))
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

    /** Identificadores de las personas que solo consultan. */
    @GetMapping("/read-only")
    suspend fun readOnly(auth: Authentication): List<String> = access.marked(auth.owner(), MemberMark.READ_ONLY)

    @PutMapping("/read-only/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun setReadOnly(auth: Authentication, @PathVariable userId: String, @RequestBody body: ReadOnlyRequest) = access.mark(auth.owner(), userId, MemberMark.READ_ONLY, body.readOnly, auth.name)

    /** Identificadores de los operadores que pueden registrar pagos en caja. */
    @GetMapping("/cashiers")
    suspend fun cashiers(auth: Authentication): List<String> = access.marked(auth.owner(), MemberMark.CASHIER)

    @PutMapping("/cashiers/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun setCashier(auth: Authentication, @PathVariable userId: String, @RequestBody body: CashierRequest) = access.mark(auth.owner(), userId, MemberMark.CASHIER, body.allowed, auth.name)

    private fun invalidDay() = InvalidInputException("day must be 1-7")
    private fun AccessSchedule.view() = ScheduleResponse(userId, zone.id, windows.map { WindowBody(it.day.value, it.from, it.to) }, updatedBy, updatedAt)
}

/** Horario, solo lectura y alcance de las claves de API. Se evalúa en cada petición, no solo al entrar: al terminar el horario la sesión deja de servir. */
class AccessScheduleFilter(private val access: AccessService) : WebFilter {
    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        if (!applies(exchange.request)) return chain.filter(exchange)
        return ReactiveSecurityContextHolder.getContext().mapNotNull<Authentication> { it.authentication }
            .flatMap { auth -> if (auth.isOwner()) Mono.just(ALLOWED) else mono { refusal(auth, exchange.request) ?: ALLOWED } }
            .defaultIfEmpty(ALLOWED)
            .flatMap { if (it == ALLOWED) chain.filter(exchange) else exchange.refuse(HttpStatus.FORBIDDEN, it.first, it.second) }
    }

    /** Las cuentas de servicio de otros productos no son personas: no tienen horario. */
    private fun applies(request: ServerHttpRequest): Boolean = request.path.value().let { it.startsWith("/api/") && !it.startsWith("/api/v1/service/") && it != "/api/v1/access/me" }

    private suspend fun refusal(auth: Authentication, request: ServerHttpRequest): Pair<String, String>? = when {
        auth is ApiKeyAuthentication -> when {
            !API_KEY_SCOPE.matches(request.path.value()) -> "api_key_scope" to "this operation is not available with an API key"
            recordsPayment(request) && !auth.canRecordPayments -> NOT_CASHIER
            else -> null
        }
        !access.allowed(auth.organizationId(), auth.name) -> "outside_schedule" to "access is not allowed at this time"
        request.method !in READS && access.readOnly(auth.organizationId(), auth.name) -> "read_only" to "this user can only read"
        recordsPayment(request) && !access.has(auth.organizationId(), auth.name, MemberMark.CASHIER) -> NOT_CASHIER
        else -> null
    }

    private fun recordsPayment(r: ServerHttpRequest) = r.method == HttpMethod.POST && RECORD_PAYMENT.matches(r.path.value())

    private companion object {
        val NOT_CASHIER = "not_cashier" to "the owner has not authorized recording payments"
        val RECORD_PAYMENT = Regex("^/api/v1/obligations/[^/]+/payments/?$")
        val ALLOWED = "" to ""
        val READS = setOf(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS)
        /** Crear y consultar cobros, registrar pagos y descargar los reportes de cobros. Los reclamos no: traen datos de contacto y relatos. Lo que exige OWNER sigue sin estar permitido. */
        val API_KEY_SCOPE = Regex("^/api/v1/(obligations(/[^/]+(/payments|/buyer|/invoice(\\.pdf)?)?)?|summary|payments/unsettled|reports/(payments\\.csv|daily\\.csv|daily))$")
    }
}
