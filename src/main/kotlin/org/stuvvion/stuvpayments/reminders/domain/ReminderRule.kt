package org.stuvvion.stuvpayments.reminders.domain

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.ReceivableBrief
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.Money

/** [days] respecto al vencimiento: negativo antes, 0 el mismo día, positivo después. */
data class ReminderRule(
    val organizationId: UUID, val enabled: Boolean, val days: List<Int>, val replyTo: String, val subject: String, val body: String, val updatedBy: String, val updatedAt: Instant,
) {
    companion object {
        const val DEFAULT_SUBJECT = "Recordatorio de pago: {concepto}"
        const val DEFAULT_BODY = "Hola, {nombre}:\n\nTe recordamos el pago de {concepto} por {importe}, con vencimiento el {vencimiento}.\n\nPuedes pagar con tarjeta aquí: {enlace}\n\nSi ya pagaste, no tienes que hacer nada.\n\n{comercio}"
        val DEFAULT_DAYS = listOf(-3, 0, 3, 7)
        private val FIELD = Regex("\\{[^{}]*}")
        private val KNOWN = setOf("{nombre}", "{concepto}", "{referencia}", "{importe}", "{vencimiento}", "{enlace}", "{comercio}")
        private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")

        fun validated(rule: ReminderRule): ReminderRule {
            val r = rule.copy(days = rule.days.distinct().sorted(), subject = rule.subject.trim(), body = rule.body.trim(), replyTo = rule.replyTo.trim())
            if (r.days.isEmpty() || r.days.size > 10 || r.days.any { it !in -30..90 }) throw InvalidInputException("days must have 1-10 values between -30 and 90")
            if (r.subject.length !in 3..150 || r.subject.any { it.isISOControl() }) throw InvalidInputException("subject must have 3-150 characters")
            if (r.body.length !in 20..3000) throw InvalidInputException("body must have 20-3000 characters")
            if ("{enlace}" !in r.body) throw InvalidInputException("body must include {enlace}")
            FIELD.findAll(r.subject + r.body).firstOrNull { it.value !in KNOWN }?.let { throw InvalidInputException("unknown field ${it.value}") }
            if (!Regex("^[^\\s@,;<>]+@[^\\s@,;<>]+\\.[^\\s@,;<>]+$").matches(r.replyTo)) throw InvalidInputException("replyTo is not valid")
            return r
        }

        /** Una sola pasada: lo que venga dentro de un nombre o concepto no se vuelve a sustituir. */
        fun fill(template: String, o: ReceivableBrief, merchant: String): String = FIELD.replace(template) { m ->
            when (m.value) {
                "{nombre}" -> o.payerName; "{concepto}" -> o.concept; "{referencia}" -> o.reference; "{importe}" -> "US$ ${Money.decimal(o.amountCents).toPlainString()}"
                "{vencimiento}" -> o.dueDate?.format(DATE) ?: "sin fecha"; "{enlace}" -> o.paymentUrl; "{comercio}" -> merchant; else -> m.value
            }
        }
    }
}

enum class ReminderStatus { SENDING, SENT, FAILED }
/** [offsetDay] null: lo envió una persona. */
data class Reminder(
    val id: UUID, val organizationId: UUID, val obligationId: UUID, val offsetDay: Int?, val dueDate: LocalDate?, val recipient: String, val by: String, val status: ReminderStatus, val attempts: Int, val createdAt: Instant,
)
