package org.stuvvion.stuvpayments

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import org.stuvvion.stuvpayments.access.domain.AccessSchedule
import org.stuvvion.stuvpayments.access.domain.AccessWindow

class AccessScheduleTest {
    private val s = AccessSchedule(
        UUID.randomUUID(), null, ZoneId.of("America/Guayaquil"),
        listOf(AccessWindow(DayOfWeek.WEDNESDAY, LocalTime.of(8, 0), LocalTime.of(18, 0)), AccessWindow(DayOfWeek.THURSDAY, LocalTime.of(20, 0), LocalTime.of(23, 59))), "ana", Instant.EPOCH,
    )

    @Test fun `hours are read in local time, not UTC`() {
        val cases = mapOf(
            "2026-12-23T12:59:59Z" to false, "2026-12-23T13:00:00Z" to true, "2026-12-23T22:59:59Z" to true, "2026-12-23T23:00:00Z" to false,
            "2026-12-24T13:00:00Z" to false, "2026-12-25T04:59:59Z" to true /* jueves 23:59:59 */, "2026-12-25T05:00:00Z" to false,
        )
        for ((at, expected) in cases) assertEquals(expected, s.allows(Instant.parse(at)), at)
    }
}
