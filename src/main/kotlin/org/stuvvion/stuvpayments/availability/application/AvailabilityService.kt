package org.stuvvion.stuvpayments.availability.application

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.stuvvion.stuvpayments.availability.domain.MonthlyAvailability
import org.stuvvion.stuvpayments.availability.domain.Span
import org.stuvvion.stuvpayments.availability.domain.monthly

interface UptimeRepository {
    /** Alarga el tramo visto hace menos de [tolerance], o empieza otro. */
    suspend fun seen(at: Instant, tolerance: Duration)
    suspend fun periods(): List<Span>
}

/**
 * Mide desde dentro: el servicio anota cada pocos segundos que sigue vivo y que su base responde. No ve los fallos del dominio, del proxy ni de la red.
 * Las pausas de hasta [TOLERANCE] no cuentan como interrupción.
 */
class AvailabilityService(private val repo: UptimeRepository, private val clock: Clock) {
    suspend fun beat() = repo.seen(clock.instant().truncatedTo(ChronoUnit.MICROS), TOLERANCE)

    suspend fun months(count: Int): List<MonthlyAvailability> {
        val now = clock.instant()
        // Si el último latido es reciente, sigue en marcha.
        return monthly(repo.periods().map { if (it.to >= now.minus(TOLERANCE)) Span(it.from, maxOf(now, it.to)) else it }, now, count.coerceIn(1, 24))
    }

    companion object { val TOLERANCE: Duration = Duration.ofSeconds(45) }
}
