package org.stuvvion.stuvpayments.reminders.adapter

import java.time.Instant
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
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.reminders.application.ReminderService
import org.stuvvion.stuvpayments.reminders.domain.Reminder
import org.stuvvion.stuvpayments.reminders.domain.ReminderRule
import org.stuvvion.stuvpayments.reminders.domain.ReminderStatus
import org.stuvvion.stuvpayments.shared.adapter.email
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner

class RuleRequest(val enabled: Boolean, val days: List<Int>, val replyTo: String, val subject: String, val body: String)
/** Antes de guardar por primera vez devuelve una propuesta apagada. [available] false: el servidor no tiene correo configurado. */
data class RuleResponse(val enabled: Boolean, val days: List<Int>, val replyTo: String, val subject: String, val body: String, val available: Boolean)
class SendRequest(val text: String)
data class ReminderResponse(val id: UUID, val automatic: Boolean, val recipient: String, val status: ReminderStatus, val createdAt: Instant)

@RestController
@RequestMapping("/api/v1")
class ReminderController(private val reminders: ReminderService) {
    @GetMapping("/reminder-rule")
    suspend fun rule(auth: Authentication): RuleResponse = reminders.rule(auth.owner())?.view()
        ?: RuleResponse(false, ReminderRule.DEFAULT_DAYS, auth.email().orEmpty(), ReminderRule.DEFAULT_SUBJECT, ReminderRule.DEFAULT_BODY, reminders.mailConfigured)

    @PutMapping("/reminder-rule")
    suspend fun save(auth: Authentication, @RequestBody b: RuleRequest): RuleResponse =
        reminders.save(ReminderRule(auth.owner(), b.enabled, b.days, b.replyTo, b.subject, b.body, auth.name, Instant.EPOCH)).view()

    @GetMapping("/obligations/{id}/reminders")
    suspend fun list(auth: Authentication, @PathVariable id: UUID): List<ReminderResponse> = reminders.list(auth.organizationId(), id).map { it.view() }

    @PostMapping("/obligations/{id}/reminders")
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun send(auth: Authentication, @PathVariable id: UUID, @RequestBody b: SendRequest): ReminderResponse =
        reminders.sendNow(auth.organizationId(), id, b.text, auth.name, auth.email()).view()

    private fun ReminderRule.view() = RuleResponse(enabled, days, replyTo, subject, body, reminders.mailConfigured)
    private fun Reminder.view() = ReminderResponse(id, offsetDay != null, recipient, status, createdAt)
}

/** Repasa cada 15 minutos lo que toca hoy: cubre reinicios y cobros creados durante el día. */
class ReminderScheduler(private val reminders: ReminderService) {
    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT15M")
    fun run() = runBlocking { reminders.sendDue() }
}
