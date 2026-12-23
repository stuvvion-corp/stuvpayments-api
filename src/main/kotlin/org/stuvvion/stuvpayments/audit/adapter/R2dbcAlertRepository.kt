package org.stuvvion.stuvpayments.audit.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.audit.application.AlertRepository
import org.stuvvion.stuvpayments.audit.application.PendingAlert
import org.stuvvion.stuvpayments.audit.domain.ActivityAlert
import org.stuvvion.stuvpayments.audit.domain.AlertKind
import org.stuvvion.stuvpayments.audit.domain.DailyActivity
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcAlertRepository(private val db: DatabaseClient) : AlertRepository {
    override suspend fun activity(from: Instant, until: Instant): List<DailyActivity> = db.sql(
        """SELECT org_id, actor, max(email) AS email,
                  count(*) FILTER (WHERE status < 400 AND action = 'POST /api/v1/payments/{id}/refund') AS refunds,
                  count(*) FILTER (WHERE status < 400 AND action = 'POST /api/v1/obligations/{id}/cancel') AS cancellations,
                  count(*) FILTER (WHERE status = 403) AS denied,
                  count(*) FILTER (WHERE status < 400 AND action LIKE 'GET /api/v1/reports/%.csv') AS downloads,
                  count(DISTINCT ip) FILTER (WHERE ip <> '') AS many_ips,
                  count(*) FILTER (WHERE status < 400 AND action = 'POST /api/v1/personal-data/erasures') AS erasures
           FROM audit_event WHERE at >= :from AND at < :until GROUP BY org_id, actor""",
    ).bind("from", from.utc()).bind("until", until.utc())
        .map { r, _ -> DailyActivity(r.uuid("org_id"), r.text("actor"), r.textOrNull("email"), AlertKind.entries.associateWith { r.long(it.name.lowercase()) }) }.flow().toList()

    override suspend fun raise(activity: DailyActivity, kind: AlertKind, count: Long, day: LocalDate, at: Instant) {
        val again = "coalesce(activity_alert.reviewed_count * 2 <= excluded.count, false)"
        db.sql(
            """INSERT INTO activity_alert (id, org_id, kind, actor, email, day, count, created_at) VALUES (:id, :org, :kind, :actor, :email, :day, :count, :at)
               ON CONFLICT (org_id, kind, actor, day) DO UPDATE SET count = excluded.count, email = excluded.email,
                   reopened = activity_alert.reopened + CASE WHEN $again THEN 1 ELSE 0 END,
                   created_at = CASE WHEN $again THEN excluded.created_at ELSE activity_alert.created_at END,
                   notified_at = CASE WHEN $again THEN NULL ELSE activity_alert.notified_at END,
                   reviewed_at = CASE WHEN $again THEN NULL ELSE activity_alert.reviewed_at END,
                   reviewed_count = CASE WHEN $again THEN NULL ELSE activity_alert.reviewed_count END
               WHERE activity_alert.count <> excluded.count""",
        ).bind("id", UUID.randomUUID()).bind("org", activity.organizationId).bind("kind", kind.name).bind("actor", activity.actor).bindOrNull("email", activity.email).bind("day", day).bind("count", count).bind("at", at.utc())
            .fetch().awaitRowsUpdated()
    }

    override suspend fun unsent(since: Instant): List<PendingAlert> = db.sql(
        """SELECT a.*, s.email AS recipient FROM activity_alert a JOIN alert_settings s ON s.org_id = a.org_id
           WHERE a.notified_at IS NULL AND a.reviewed_at IS NULL AND a.created_at >= :since AND s.email <> '' ORDER BY a.created_at LIMIT 100""",
    ).bind("since", since.utc()).map { r, _ -> PendingAlert(r.alert(), r.text("recipient")) }.flow().toList()

    override suspend fun markSent(alert: ActivityAlert, at: Instant) {
        db.sql("UPDATE activity_alert SET notified_at = :at WHERE id = :id AND reopened = :reopened").bind("at", at.utc()).bind("id", alert.id).bind("reopened", alert.reopened).fetch().awaitRowsUpdated()
    }

    override suspend fun list(organizationId: UUID, limit: Int): List<ActivityAlert> =
        db.sql("SELECT * FROM activity_alert WHERE org_id = :org ORDER BY reviewed_at IS NOT NULL, created_at DESC LIMIT :limit").bind("org", organizationId).bind("limit", limit).map { r, _ -> r.alert() }.flow().toList()

    override suspend fun exists(organizationId: UUID, id: UUID): Boolean =
        db.sql("SELECT id FROM activity_alert WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.uuid("id") }.awaitOneOrNull() != null

    override suspend fun review(id: UUID, note: String, by: String, at: Instant): Boolean =
        db.sql("UPDATE activity_alert SET reviewed_at = :at, reviewed_by = :by, reviewed_count = count, note = :note WHERE id = :id AND reviewed_at IS NULL")
            .bind("at", at.utc()).bind("by", by).bind("note", note).bind("id", id).fetch().awaitRowsUpdated() == 1L

    override suspend fun email(organizationId: UUID): String? = db.sql("SELECT email FROM alert_settings WHERE org_id = :org").bind("org", organizationId).map { r, _ -> r.text("email") }.awaitOneOrNull()

    override suspend fun saveEmail(organizationId: UUID, email: String) {
        db.sql("INSERT INTO alert_settings (org_id, email) VALUES (:org, :email) ON CONFLICT (org_id) DO UPDATE SET email = excluded.email").bind("org", organizationId).bind("email", email).fetch().awaitRowsUpdated()
    }

    private fun Readable.alert() = ActivityAlert(
        uuid("id"), uuid("org_id"), AlertKind.valueOf(text("kind")), text("actor"), textOrNull("email"), get("day", LocalDate::class.java)!!, long("count"), instant("created_at"),
        instantOrNull("reviewed_at"), textOrNull("note"), get("reopened", Int::class.javaObjectType)!!,
    )
}
