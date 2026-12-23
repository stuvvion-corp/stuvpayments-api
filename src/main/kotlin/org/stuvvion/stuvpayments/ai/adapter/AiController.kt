package org.stuvvion.stuvpayments.ai.adapter

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.ai.application.AssistantService
import org.stuvvion.stuvpayments.ai.application.ReminderTone
import org.stuvvion.stuvpayments.ai.application.TokenService
import org.stuvvion.stuvpayments.ai.domain.AiOperation
import org.stuvvion.stuvpayments.ai.domain.EntryKind
import org.stuvvion.stuvpayments.ai.domain.TokenPackage
import org.stuvvion.stuvpayments.collections.api.ReceivableFilter
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.shared.adapter.email
import org.stuvvion.stuvpayments.shared.adapter.isOwner
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

data class TokenEntryResponse(val kind: EntryKind, val tokens: Long, val at: Instant, val operation: AiOperation?)
/** [packages] vacío: todavía no se venden. [entries] solo para el propietario. */
data class TokenStatusResponse(val available: Long, val packages: List<TokenPackage>, val entries: List<TokenEntryResponse>)
class PurchaseRequest(val tokens: Long)
data class PurchaseResponse(val paymentUrl: String)
class ReminderRequest(val tone: ReminderTone = ReminderTone.FRIENDLY)
class QuestionRequest(val question: String)
data class TextResponse(val text: String)
data class FoundResponse(val id: UUID, val reference: String, val payerName: String, val concept: String, val amountCents: Long, val dueDate: LocalDate?, val status: String)
data class AnswerResponse(val understood: Boolean, val filter: ReceivableFilter?, val count: Long, val totalCents: Long, val items: List<FoundResponse>)

@RestController
@RequestMapping("/api/v1/ai")
class AiController(private val assistant: AssistantService, private val tokens: TokenService, private val receivables: ReceivablesApi) {

    @GetMapping("/tokens")
    suspend fun status(auth: Authentication): TokenStatusResponse = tokens.status(auth.organizationId()).let { s ->
        TokenStatusResponse(s.available, s.packages, if (auth.isOwner()) s.entries.map { TokenEntryResponse(it.kind, it.delta, it.at, it.operation) } else emptyList())
    }

    /** Devuelve la página donde se paga. Los tokens se activan solos cuando Nuvei confirma el pago. */
    @PostMapping("/tokens/purchases")
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun buy(auth: Authentication, @RequestHeader("Idempotency-Key") key: String, @RequestBody body: PurchaseRequest): PurchaseResponse {
        val org = auth.owner()
        val email = auth.email() ?: throw InvalidInputException("the session has no email")
        return PurchaseResponse(tokens.buy(org, key, body.tokens, email, auth.name, receivables::issue).paymentUrl)
    }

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
