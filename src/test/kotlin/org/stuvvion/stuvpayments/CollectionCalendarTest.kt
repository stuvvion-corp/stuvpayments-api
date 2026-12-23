package org.stuvvion.stuvpayments

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import org.stuvvion.stuvpayments.collections.domain.CollectionCalendar
import org.stuvvion.stuvpayments.shared.adapter.Csv

class CollectionCalendarTest {
    private fun day(v: String) = LocalDate.parse(v)
    private fun at(v: String) = Instant.parse("$v-05:00")

    @Test fun `collections after the cutoff go to the next working day`() {
        val c = CollectionCalendar(LocalTime.of(17, 0), true, setOf(day("2026-12-25")))
        assertEquals(day("2026-12-23"), c.dayOf(at("2026-12-23T16:59:59")))
        assertEquals(day("2026-12-24"), c.dayOf(at("2026-12-23T17:00:00")))
        // Jueves tras el corte: viernes feriado y fin de semana.
        assertEquals(day("2026-12-28"), c.dayOf(at("2026-12-24T18:00:00")))
        assertEquals(day("2026-12-28"), c.dayOf(at("2026-12-26T09:00:00")))
    }

    @Test fun `without a calendar the day is the one in Ecuador`() {
        assertEquals(day("2026-12-26"), CollectionCalendar().dayOf(at("2026-12-26T23:59:00")))
    }

    @Test fun `text cells cannot become formulas`() {
        assertEquals("'=1+1;\"a;\"\"b\"\"\";-3,50;;7\r\n", Csv.line(listOf("=1+1", "a;\"b\"", "-3,50", null, 7)))
    }
}
