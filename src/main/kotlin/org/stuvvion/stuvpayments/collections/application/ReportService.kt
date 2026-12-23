package org.stuvvion.stuvpayments.collections.application

import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import org.stuvvion.stuvpayments.collections.domain.CollectionCalendar
import org.stuvvion.stuvpayments.collections.domain.DailyClose
import org.stuvvion.stuvpayments.collections.domain.PaymentReportRow
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

/** Cierre diario y reportes, por día contable. */
class ReportService(private val repo: CollectionRepository, private val clock: Clock) {
    suspend fun calendar(organizationId: UUID): CollectionCalendar = repo.calendar(organizationId) ?: CollectionCalendar()

    /** Vale para lo que se cobre desde ahora. */
    suspend fun saveCalendar(organizationId: UUID, calendar: CollectionCalendar, by: String): CollectionCalendar {
        if (calendar.holidays.size > MAX_HOLIDAYS) throw InvalidInputException("at most $MAX_HOLIDAYS holidays")
        repo.saveCalendar(organizationId, calendar, by, clock.instant().truncatedTo(ChronoUnit.MICROS))
        return calendar
    }

    suspend fun daily(organizationId: UUID, from: LocalDate, to: LocalDate): List<DailyClose> {
        EcuadorTime.requireRange(from, to)
        return repo.dailyCloses(organizationId, from, to)
    }

    fun payments(organizationId: UUID, from: LocalDate, to: LocalDate): Flow<PaymentReportRow> {
        EcuadorTime.requireRange(from, to)
        return repo.paymentReport(organizationId, from, to)
    }

    private companion object { const val MAX_HOLIDAYS = 100 }
}
