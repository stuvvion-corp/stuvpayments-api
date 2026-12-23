package org.stuvvion.stuvpayments.shared.domain

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

object EcuadorTime {
    val ZONE: ZoneId = ZoneId.of("America/Guayaquil")
    private const val MAX_DAYS = 366L

    fun local(at: Instant): LocalDateTime = LocalDateTime.ofInstant(at, ZONE)
    fun startOf(day: LocalDate): Instant = day.atStartOfDay(ZONE).toInstant()

    /** Límite de los reportes por fechas. */
    fun requireRange(from: LocalDate, to: LocalDate) {
        if (to < from || to > from.plusDays(MAX_DAYS - 1)) throw InvalidInputException("dates must cover 1-$MAX_DAYS days")
    }
}
