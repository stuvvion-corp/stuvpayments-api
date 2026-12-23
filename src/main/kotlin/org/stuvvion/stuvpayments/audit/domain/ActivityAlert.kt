package org.stuvvion.stuvpayments.audit.domain

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** [limit]: cuántas veces en un día hacen falta para avisar. Una conexión (clave de API) tiene su propio límite. */
enum class AlertKind(private val person: Long, private val connection: Long) {
    REFUNDS(5, 5), CANCELLATIONS(10, 10), DENIED(10, 10), DOWNLOADS(20, 200), MANY_IPS(4, 4), ERASURES(5, 5);

    fun limit(actor: String) = if (actor.startsWith("API: ")) connection else person
}

/** Lo que hizo una persona o conexión en un día. */
class DailyActivity(val organizationId: UUID, val actor: String, val email: String?, val counts: Map<AlertKind, Long>) {
    fun unusual(): Map<AlertKind, Long> = counts.filter { (kind, n) -> n >= kind.limit(actor) }
}

data class ActivityAlert(
    val id: UUID, val organizationId: UUID, val kind: AlertKind, val actor: String, val email: String?, val day: LocalDate, val count: Long, val createdAt: Instant,
    val reviewedAt: Instant?, val note: String?, val reopened: Int,
)
