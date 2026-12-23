package org.stuvvion.stuvpayments.access.adapter

import io.r2dbc.spi.Readable
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.access.application.AccessRepository
import org.stuvvion.stuvpayments.access.domain.AccessSchedule
import org.stuvvion.stuvpayments.access.domain.AccessWindow
import org.stuvvion.stuvpayments.access.domain.MemberMark
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcAccessRepository(private val db: DatabaseClient) : AccessRepository {
    override suspend fun effective(organizationId: UUID, userId: String): AccessSchedule? =
        db.sql("SELECT * FROM access_schedule WHERE org_id = :org AND user_id IN (:user, '*') AND windows IS NOT NULL ORDER BY (user_id = '*') LIMIT 1")
            .bind("org", organizationId).bind("user", userId).map { r, _ -> r.schedule() }.awaitOneOrNull()

    override suspend fun all(organizationId: UUID): List<AccessSchedule> =
        db.sql("SELECT * FROM access_schedule WHERE org_id = :org AND windows IS NOT NULL ORDER BY user_id").bind("org", organizationId).map { r, _ -> r.schedule() }.flow().toList()

    override suspend fun save(schedule: AccessSchedule) {
        db.sql(
            """INSERT INTO access_schedule (org_id, user_id, time_zone, windows, updated_by, updated_at) VALUES (:org, :user, :zone, :windows, :by, :at)
               ON CONFLICT (org_id, user_id) DO UPDATE SET time_zone = excluded.time_zone, windows = excluded.windows, updated_by = excluded.updated_by, updated_at = excluded.updated_at""",
        ).bind("org", schedule.organizationId).bind("user", schedule.userId ?: "*").bind("zone", schedule.zone.id)
            .bind("windows", schedule.windows.joinToString(",") { "${it.day.value}|${it.from}|${it.to}" }).bind("by", schedule.updatedBy).bind("at", schedule.updatedAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun remove(organizationId: UUID, userId: String?, by: String, at: Instant) {
        db.sql("UPDATE access_schedule SET windows = NULL, updated_by = :by, updated_at = :at WHERE org_id = :org AND user_id = :user")
            .bind("by", by).bind("at", at.utc()).bind("org", organizationId).bind("user", userId ?: "*").fetch().awaitRowsUpdated()
    }

    override suspend fun has(organizationId: UUID, userId: String, mark: MemberMark): Boolean =
        db.sql("SELECT active FROM ${mark.table()} WHERE org_id = :org AND user_id = :user").bind("org", organizationId).bind("user", userId).map { r, _ -> r.bool("active") }.awaitOneOrNull() ?: false

    override suspend fun marked(organizationId: UUID, mark: MemberMark): List<String> =
        db.sql("SELECT user_id FROM ${mark.table()} WHERE org_id = :org AND active ORDER BY user_id").bind("org", organizationId).map { r, _ -> r.text("user_id") }.flow().toList()

    override suspend fun mark(organizationId: UUID, userId: String, mark: MemberMark, on: Boolean, by: String, at: Instant) {
        db.sql(
            """INSERT INTO ${mark.table()} (org_id, user_id, active, updated_by, updated_at) VALUES (:org, :user, :active, :by, :at)
               ON CONFLICT (org_id, user_id) DO UPDATE SET active = excluded.active, updated_by = excluded.updated_by, updated_at = excluded.updated_at""",
        ).bind("org", organizationId).bind("user", userId).bind("active", on).bind("by", by).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    private fun MemberMark.table() = when (this) { MemberMark.READ_ONLY -> "read_only_member"; MemberMark.CASHIER -> "cashier_member" }

    private fun Readable.schedule() = AccessSchedule(
        uuid("org_id"), text("user_id").takeIf { it != "*" }, ZoneId.of(text("time_zone")),
        text("windows").split(',').filter { it.isNotEmpty() }.map { w -> w.split('|').let { AccessWindow(DayOfWeek.of(it[0].toInt()), LocalTime.parse(it[1]), LocalTime.parse(it[2])) } },
        text("updated_by"), instant("updated_at"),
    )
}
