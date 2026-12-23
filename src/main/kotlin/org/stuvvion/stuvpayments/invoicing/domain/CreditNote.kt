package org.stuvvion.stuvpayments.invoicing.domain

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID

enum class CreditNoteStatus {
    PENDING,
    /** Emitida; falta la autorización del SRI. */ SENT,
    AUTHORIZED,
    REJECTED,
    /** La factura es a consumidor final: el SRI no admite corregirla con nota de crédito. */ NOT_ALLOWED,
}

/** Nota de crédito por el total de la factura de [paymentId]. [request]: como en [Invoice]. */
data class CreditNote(
    val paymentId: UUID, val organizationId: UUID, val createdAt: Instant, val status: CreditNoteStatus = CreditNoteStatus.PENDING, val request: String? = null, val revision: Int = 0,
    val externalId: UUID? = null, val accessKey: String? = null, val authorizationNumber: String? = null, val authorizedAt: Instant? = null, val lastError: String? = null, val attempts: Int = 0,
    val nextAttemptAt: Instant? = createdAt,
) {
    val idempotencyKey get() = "stuvpayments-$paymentId-nc-$revision"
    /** No saldrá sola: alguien tiene que corregirla o anotar cómo se resolvió. */
    val stopped get() = status == CreditNoteStatus.REJECTED || status == CreditNoteStatus.NOT_ALLOWED

    fun later(error: String?, now: Instant) = copy(lastError = error?.take(Retries.MAX_ERROR), attempts = attempts + 1, nextAttemptAt = Retries.next(attempts, now))
    fun stop(status: CreditNoteStatus, error: String? = null) = copy(status = status, lastError = error?.take(Retries.MAX_ERROR), nextAttemptAt = null)
}

/** Lo que dice la clave de acceso del SRI: ddMMaaaa, tipo (2), RUC (13), ambiente (1), establecimiento (3), punto (3), secuencial (9)… 49 dígitos. */
class AccessKey(private val value: String) {
    init { require(value.length == 49 && value.all { it in '0'..'9' }) { "invalid access key" } }

    val issueDate: LocalDate get() = LocalDate.parse(value.take(8), DateTimeFormatter.ofPattern("ddMMuuuu"))
    /** 001-001-000000001 */
    val number get() = "${value.substring(24, 27)}-${value.substring(27, 30)}-${value.substring(30, 39)}"
}
