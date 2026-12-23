package org.stuvvion.stuvpayments.access.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** Franja de un día, de [from] (incluida) a [to] (excluida). Un turno que cruza la medianoche son dos franjas; "24:00" se escribe 23:59 y cubre ese minuto. */
data class AccessWindow(val day: DayOfWeek, val from: LocalTime, val to: LocalTime) {
    fun contains(d: DayOfWeek, t: LocalTime) = d == day && t >= from && (t < to || to == END_OF_DAY)

    companion object { val END_OF_DAY: LocalTime = LocalTime.of(23, 59) }
}

/** [userId] null: regla general de la organización. La de una persona sustituye a la general, no se suma. */
data class AccessSchedule(val organizationId: UUID, val userId: String?, val zone: ZoneId, val windows: List<AccessWindow>, val updatedBy: String, val updatedAt: Instant) {
    fun allows(at: Instant): Boolean {
        val local = at.atZone(zone)
        return windows.any { it.contains(local.dayOfWeek, local.toLocalTime()) }
    }
}
