package org.stuvvion.stuvpayments.claims.domain

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

enum class ClaimKind { NOT_RECOGNIZED, DUPLICATE, WRONG_AMOUNT, NOT_REFLECTED, REFUND, OTHER }

/** [createdBy] null: lo presentó quien paga. [dueOn]: último día para responder, de Ecuador. */
data class Claim(
    val id: UUID, val organizationId: UUID, val number: Long, val obligationId: UUID, val content: ClaimContent, val createdBy: String?, val createdAt: Instant, val dueOn: LocalDate,
    val answer: String? = null, val answeredBy: String? = null, val answeredAt: Instant? = null,
) {
    val label get() = label(number)
    fun overdue(today: LocalDate) = answeredAt == null && today > dueOn

    companion object { fun label(number: Long) = "R-%06d".format(number) }
}

/** Datos mínimos del libro de reclamos (art. 5 del Reglamento a la Ley de Defensa del Consumidor): motivo, fecha del inconveniente y pedido. */
data class ClaimContent(val kind: ClaimKind, val claimant: String, val contact: String, val description: String, val happenedOn: LocalDate, val request: String) {
    fun validated(today: LocalDate): ClaimContent = copy(
        claimant = text("claimant", claimant, 3, 100, false), contact = text("contact", contact, 7, 250, false), description = text("description", description, 10, 2000, true), request = text("request", request, 3, 500, true),
    ).also { if (happenedOn > today || happenedOn < today.minusYears(5)) throw InvalidInputException("happenedOn must be within the last 5 years") }

    companion object {
        fun text(field: String, value: String, min: Int, max: Int, lines: Boolean): String = value.trim().replace("\r\n", "\n").also {
            if (it.length !in min..max || it.any { c -> c.isISOControl() && !(lines && c == '\n') }) throw InvalidInputException("$field must have $min-$max characters")
        }
    }
}

/** De los recibidos en los últimos 30 días: [onTimePercent] y [averageHours] cuentan solo los respondidos. */
data class ClaimSummary(val open: Long, val overdue: Long, val received: Long, val answered: Long, val onTimePercent: Int?, val averageHours: Double?)
