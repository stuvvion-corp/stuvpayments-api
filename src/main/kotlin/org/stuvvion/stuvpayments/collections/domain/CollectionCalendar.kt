package org.stuvvion.stuvpayments.collections.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime

/** Asigna cada cobro a un día contable. Lo cobrado desde la hora de corte ([cutoff], de Ecuador) pasa al día siguiente; fines de semana y feriados pasan al siguiente día hábil si así se configura. */
data class CollectionCalendar(val cutoff: LocalTime? = null, val skipWeekends: Boolean = false, val holidays: Set<LocalDate> = emptySet()) {
    fun dayOf(at: Instant): LocalDate {
        val local = EcuadorTime.local(at)
        val first = local.toLocalDate().let { if (cutoff != null && local.toLocalTime() >= cutoff) it.plusDays(1) else it }
        return generateSequence(first) { it.plusDays(1) }.first { it !in holidays && !(skipWeekends && it.dayOfWeek in WEEKEND) }
    }

    private companion object { val WEEKEND = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) }
}

/** Totales de un día contable y un medio. Lo devuelto cuenta en el día de la devolución. [netCents]: abonado o cobrado directamente, de los pagos de ese día. */
data class DailyClose(val day: LocalDate, val channel: PaymentChannel, val count: Long, val grossCents: Long, val refundCount: Long, val refundCents: Long, val settledCount: Long, val netCents: Long)

data class PaymentReportRow(val payment: Payment, val obligation: Obligation, val reversedBusinessDate: LocalDate?)
