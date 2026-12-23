package org.stuvvion.stuvpayments.audit.adapter

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.audit.application.AlertService
import org.stuvvion.stuvpayments.audit.domain.AlertKind
import org.stuvvion.stuvpayments.shared.adapter.isOwner
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner

data class AlertResponse(val id: UUID, val kind: AlertKind, val who: String, val day: LocalDate, val count: Long, val createdAt: Instant, val reviewedAt: Instant?, val note: String?)
class ReviewRequest(val note: String)
class AlertEmailRequest(val email: String)
/** [available] false: el servidor no tiene correo configurado. */
data class AlertSettingsResponse(val email: String, val available: Boolean)

@RestController
@RequestMapping("/api/v1")
class AlertController(private val alerts: AlertService) {
    @GetMapping("/alerts")
    suspend fun list(auth: Authentication, @RequestParam(defaultValue = "100") limit: Int): List<AlertResponse> =
        alerts.list(auth.organizationId(), auth.name, auth.isOwner(), limit).map { AlertResponse(it.id, it.kind, it.email ?: it.actor, it.day, it.count, it.createdAt, it.reviewedAt, it.note) }

    @PostMapping("/alerts/{id}/review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun review(auth: Authentication, @PathVariable id: UUID, @RequestBody b: ReviewRequest) = alerts.review(auth.owner(), id, b.note, auth.name)

    @GetMapping("/alert-settings")
    suspend fun settings(auth: Authentication) = AlertSettingsResponse(alerts.email(auth.owner()), alerts.mailConfigured)

    @PutMapping("/alert-settings")
    suspend fun save(auth: Authentication, @RequestBody b: AlertEmailRequest) = AlertSettingsResponse(alerts.saveEmail(auth.owner(), b.email), alerts.mailConfigured)
}

class AlertScheduler(private val alerts: AlertService) {
    @Scheduled(initialDelayString = "PT2M", fixedDelayString = "PT5M")
    fun run() = runBlocking { alerts.scan() }
}
