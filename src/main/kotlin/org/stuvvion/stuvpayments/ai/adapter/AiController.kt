package org.stuvvion.stuvpayments.ai.adapter

import java.time.LocalDate
import java.util.UUID
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.ai.application.AssistantService
import org.stuvvion.stuvpayments.ai.application.ReminderTone
import org.stuvvion.stuvpayments.ai.application.TokenService
import org.stuvvion.stuvpayments.collections.api.ReceivableFilter
import org.stuvvion.stuvpayments.shared.adapter.organizationId

/** [limit] 0: el plan de la organización no incluye IA. Los planes se contratan en Manager. */
data class TokenStatusResponse(val limit: Long, val used: Long, val available: Long, val renewsOn: LocalDate)
class ReminderRequest(val tone: ReminderTone = ReminderTone.FRIENDLY)
class QuestionRequest(val question: String)
data class TextResponse(val text: String)
data class FoundResponse(val id: UUID, val reference: String, val payerName: String, val concept: String, val amountCents: Long, val dueDate: LocalDate?, val status: String)
data class AnswerResponse(val understood: Boolean, val filter: ReceivableFilter?, val count: Long, val totalCents: Long, val items: List<FoundResponse>)

@RestController
@RequestMapping("/api/v1/ai")
class AiController(private val assistant: AssistantService, private val tokens: TokenService) {

    @GetMapping("/tokens")
    suspend fun status(auth: Authentication): TokenStatusResponse = tokens.status(auth.organizationId()).let { TokenStatusResponse(it.limit, it.used, it.available, it.renewsOn) }

    @PostMapping("/incidents/{id}/explanation")
    suspend fun explain(auth: Authentication, @PathVariable id: UUID) = TextResponse(assistant.explainIncident(auth.organizationId(), auth.name, id))

    @PostMapping("/obligations/{id}/reminder")
    suspend fun reminder(auth: Authentication, @PathVariable id: UUID, @RequestBody body: ReminderRequest) =
        TextResponse(assistant.draftReminder(auth.organizationId(), auth.name, id, body.tone))

    @PostMapping("/questions")
    suspend fun question(auth: Authentication, @RequestBody body: QuestionRequest): AnswerResponse = assistant.ask(auth.organizationId(), auth.name, body.question).let { a ->
        AnswerResponse(a.understood, a.filter, a.matches?.count ?: 0, a.matches?.totalCents ?: 0,
            a.matches?.items.orEmpty().map { FoundResponse(it.id, it.reference, it.payerName, it.concept, it.amountCents, it.dueDate, it.status) })
    }
}
