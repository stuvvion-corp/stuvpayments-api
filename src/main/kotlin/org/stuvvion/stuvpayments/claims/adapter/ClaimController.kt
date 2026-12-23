package org.stuvvion.stuvpayments.claims.adapter

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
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
import org.stuvvion.stuvpayments.claims.application.ClaimService
import org.stuvvion.stuvpayments.claims.domain.Claim
import org.stuvvion.stuvpayments.claims.domain.ClaimContent
import org.stuvvion.stuvpayments.claims.domain.ClaimKind
import org.stuvvion.stuvpayments.claims.domain.ClaimSummary
import org.stuvvion.stuvpayments.shared.adapter.Csv
import org.stuvvion.stuvpayments.shared.adapter.email
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime

class AnswerRequest(val text: String)
data class ClaimSettingsBody(val responseDays: Int)

/** [fromPayer]: lo presentó la persona desde la página de pago. [emailed]: solo al responder, si la respuesta también salió por correo. */
data class ClaimResponse(
    val id: UUID, val number: String, val obligationId: UUID, val kind: ClaimKind, val claimant: String, val contact: String, val description: String, val happenedOn: LocalDate, val request: String,
    val fromPayer: Boolean, val createdAt: Instant, val dueOn: LocalDate, val overdue: Boolean, val answer: String?, val answeredAt: Instant?, val emailed: Boolean?,
)

@RestController
@RequestMapping("/api/v1")
class ClaimController(private val claims: ClaimService) {
    @GetMapping("/claims")
    suspend fun list(auth: Authentication, @RequestParam(defaultValue = "false") answered: Boolean, @RequestParam(defaultValue = "100") limit: Int): List<ClaimResponse> =
        claims.list(auth.organizationId(), answered, limit).map { it.view() }

    @GetMapping("/claims/summary")
    suspend fun summary(auth: Authentication): ClaimSummary = claims.summary(auth.organizationId())

    @GetMapping("/obligations/{id}/claims")
    suspend fun ofObligation(auth: Authentication, @PathVariable id: UUID): List<ClaimResponse> = claims.ofObligation(auth.organizationId(), id).map { it.view() }

    /** Reclamo recibido en persona, por teléfono o por mensaje. */
    @PostMapping("/obligations/{id}/claims")
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun register(auth: Authentication, @PathVariable id: UUID, @RequestBody b: ClaimContent): ClaimResponse = claims.register(auth.organizationId(), id, b, auth.name).view()

    @PostMapping("/claims/{id}/answer")
    suspend fun answer(auth: Authentication, @PathVariable id: UUID, @RequestBody b: AnswerRequest): ClaimResponse =
        claims.answer(auth.organizationId(), id, b.text, auth.name, auth.email()).let { it.claim.view(it.emailed) }

    @GetMapping("/claim-settings")
    suspend fun settings(auth: Authentication) = ClaimSettingsBody(claims.responseDays(auth.organizationId()))

    @PutMapping("/claim-settings")
    suspend fun save(auth: Authentication, @RequestBody b: ClaimSettingsBody): ClaimSettingsBody { claims.saveResponseDays(auth.owner(), b.responseDays); return b }

    /** Por fecha de recepción. */
    @GetMapping("/reports/claims.csv")
    suspend fun csv(auth: Authentication, @RequestParam from: LocalDate, @RequestParam to: LocalDate): ResponseEntity<Flow<String>> = Csv.file(
        "reclamos-$from-$to.csv",
        listOf("numero", "recibido", "canal", "motivo", "persona", "contacto", "fecha_del_problema", "que_paso", "que_pide", "responder_hasta", "respondido", "a_tiempo", "respuesta", "respondido_por"),
        claims.export(auth.organizationId(), from, to).map { c ->
            val onTime = c.answeredAt?.let { EcuadorTime.local(it).toLocalDate() <= c.dueOn } ?: if (c.overdue(claims.today())) false else null
            listOf(c.label, c.createdAt, if (c.createdBy == null) "Página de pago" else "Organización", c.content.kind.label(), c.content.claimant, c.content.contact, c.content.happenedOn, c.content.description, c.content.request,
                c.dueOn, c.answeredAt, onTime?.let { if (it) "Sí" else "No" }, c.answer, c.answeredBy)
        },
    )

    private fun Claim.view(emailed: Boolean? = null) = ClaimResponse(
        id, label, obligationId, content.kind, content.claimant, content.contact, content.description, content.happenedOn, content.request, createdBy == null, createdAt, dueOn, overdue(claims.today()), answer, answeredAt, emailed,
    )
}

internal fun ClaimKind.label() = when (this) {
    ClaimKind.NOT_RECOGNIZED -> "No reconozco este cobro"
    ClaimKind.DUPLICATE -> "Me cobraron dos veces"
    ClaimKind.WRONG_AMOUNT -> "El valor no es correcto"
    ClaimKind.NOT_REFLECTED -> "Pagué y sigue pendiente"
    ClaimKind.REFUND -> "Pido una devolución"
    ClaimKind.OTHER -> "Otro motivo"
}
