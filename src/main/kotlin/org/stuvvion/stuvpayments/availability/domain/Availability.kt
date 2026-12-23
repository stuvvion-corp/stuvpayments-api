package org.stuvvion.stuvpayments.availability.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime

data class Span(val from: Instant, val to: Instant)
/** [percent] se redondea hacia abajo: solo es 100 si no hubo interrupciones. */
data class MonthlyAvailability(val month: YearMonth, val percent: BigDecimal, val downSeconds: Long, val outages: List<Span>)

/** Meses de Ecuador, del más reciente al más antiguo. Lo anterior al primer tramo no se mide. [up]: tramos en funcionamiento, que pueden solaparse. */
fun monthly(up: List<Span>, now: Instant, months: Int): List<MonthlyAvailability> {
    val sorted = up.sortedBy { it.from }
    val start = sorted.firstOrNull()?.from ?: return emptyList()
    val gaps = buildList {
        var end = start
        for (s in sorted) { if (s.from > end) add(Span(end, s.from)); end = maxOf(end, s.to) }
        if (now > end) add(Span(end, now))
    }
    val current = YearMonth.from(EcuadorTime.local(now))
    return (0L until months).map { current.minusMonths(it) }.mapNotNull { m ->
        val from = maxOf(start, EcuadorTime.startOf(m.atDay(1)))
        val to = minOf(now, EcuadorTime.startOf(m.plusMonths(1).atDay(1)))
        if (to <= from) return@mapNotNull null
        val outages = gaps.filter { it.from < to && it.to > from }.map { Span(maxOf(it.from, from), minOf(it.to, to)) }
        val down = outages.sumOf { Duration.between(it.from, it.to).toMillis() }
        val total = Duration.between(from, to).toMillis().coerceAtLeast(1)
        MonthlyAvailability(m, BigDecimal(total - down).multiply(BigDecimal(100)).divide(BigDecimal(total), 3, RoundingMode.DOWN), down / 1000, outages.reversed())
    }
}
