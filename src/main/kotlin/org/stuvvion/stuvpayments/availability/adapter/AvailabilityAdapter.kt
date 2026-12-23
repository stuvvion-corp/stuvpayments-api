package org.stuvvion.stuvpayments.availability.adapter

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.availability.application.AvailabilityService
import org.stuvvion.stuvpayments.availability.application.UptimeRepository
import org.stuvvion.stuvpayments.availability.domain.MonthlyAvailability
import org.stuvvion.stuvpayments.availability.domain.Span
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcUptimeRepository(private val db: DatabaseClient) : UptimeRepository {
    override suspend fun seen(at: Instant, tolerance: Duration) {
        val extended = db.sql("UPDATE uptime_period SET last_seen = greatest(last_seen, :at) WHERE last_seen BETWEEN :from AND :to").bind("at", at.utc()).bind("from", at.minus(tolerance).utc()).bind("to", at.plus(tolerance).utc())
            .fetch().awaitRowsUpdated()
        if (extended == 0L) db.sql("INSERT INTO uptime_period (id, started_at, last_seen) VALUES (:id, :at, :at)").bind("id", UUID.randomUUID()).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun periods(): List<Span> = db.sql("SELECT started_at, last_seen FROM uptime_period ORDER BY started_at").map { r, _ -> Span(r.instant("started_at"), r.instant("last_seen")) }.flow().toList()
}

/** Es la del servicio completo, igual para todas las organizaciones. */
@RestController
class AvailabilityController(private val availability: AvailabilityService) {
    @GetMapping("/api/v1/availability")
    suspend fun months(@RequestParam(defaultValue = "12") months: Int): List<MonthlyAvailability> = availability.months(months)
}

class UptimeScheduler(private val availability: AvailabilityService) {
    @Scheduled(initialDelayString = "PT1S", fixedDelayString = "PT15S")
    fun run() = runBlocking { availability.beat() }
}
