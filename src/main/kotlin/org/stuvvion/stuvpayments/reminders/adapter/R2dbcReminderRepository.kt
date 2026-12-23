package org.stuvvion.stuvpayments.reminders.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOne
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.reminders.application.ReminderRepository
import org.stuvvion.stuvpayments.reminders.domain.Reminder
import org.stuvvion.stuvpayments.reminders.domain.ReminderRule
import org.stuvvion.stuvpayments.reminders.domain.ReminderStatus
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcReminderRepository(private val db: DatabaseClient) : ReminderRepository {
    override suspend fun rule(organizationId: UUID): ReminderRule? =
        db.sql("SELECT * FROM reminder_rule WHERE org_id = :org").bind("org", organizationId).map { r, _ -> r.rule() }.awaitOneOrNull()

    override suspend fun save(rule: ReminderRule) {
        db.sql(
            """INSERT INTO reminder_rule (org_id, enabled, days, reply_to, subject, body, updated_by, updated_at) VALUES (:org, :enabled, :days, :reply, :subject, :body, :by, :at)
               ON CONFLICT (org_id) DO UPDATE SET enabled = excluded.enabled, days = excluded.days, reply_to = excluded.reply_to, subject = excluded.subject, body = excluded.body,
                   updated_by = excluded.updated_by, updated_at = excluded.updated_at""",
        ).bind("org", rule.organizationId).bind("enabled", rule.enabled).bind("days", rule.days.joinToString(",")).bind("reply", rule.replyTo).bind("subject", rule.subject).bind("body", rule.body)
            .bind("by", rule.updatedBy).bind("at", rule.updatedAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun enabledRules(): List<ReminderRule> = db.sql("SELECT * FROM reminder_rule WHERE enabled ORDER BY org_id").map { r, _ -> r.rule() }.flow().toList()

    override suspend fun insert(r: Reminder): Boolean = db.sql(
        """INSERT INTO reminder (id, org_id, obligation_id, offset_day, due_date, recipient, sent_by, status, attempts, created_at, updated_at)
           VALUES (:id, :org, :obligation, :day, :due, :to, :by, :status, :attempts, :at, :at) ON CONFLICT (obligation_id, offset_day) DO NOTHING""",
    ).bind("id", r.id).bind("org", r.organizationId).bind("obligation", r.obligationId).bindOrNull("day", r.offsetDay).bindOrNull("due", r.dueDate).bind("to", r.recipient).bind("by", r.by)
        .bind("status", r.status.name).bind("attempts", r.attempts).bind("at", r.createdAt.utc()).fetch().awaitRowsUpdated() == 1L

    override suspend fun retry(obligationId: UUID, offsetDay: Int, idleSince: Instant, maxAttempts: Int, at: Instant): Reminder? = db.sql(
        """UPDATE reminder SET status = 'SENDING', attempts = attempts + 1, updated_at = :at
           WHERE obligation_id = :id AND offset_day = :day AND status <> 'SENT' AND updated_at < :idle AND attempts < :max RETURNING *""",
    ).bind("at", at.utc()).bind("id", obligationId).bind("day", offsetDay).bind("idle", idleSince.utc()).bind("max", maxAttempts).map { r, _ -> r.reminder() }.awaitOneOrNull()

    override suspend fun finish(id: UUID, status: ReminderStatus, at: Instant) {
        db.sql("UPDATE reminder SET status = :status, updated_at = :at WHERE id = :id").bind("status", status.name).bind("at", at.utc()).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun list(organizationId: UUID, obligationId: UUID): List<Reminder> =
        db.sql("SELECT * FROM reminder WHERE org_id = :org AND obligation_id = :id ORDER BY created_at DESC").bind("org", organizationId).bind("id", obligationId).map { r, _ -> r.reminder() }.flow().toList()

    override suspend fun manualSince(obligationId: UUID, since: Instant): Int =
        db.sql("SELECT count(*) AS n FROM reminder WHERE obligation_id = :id AND offset_day IS NULL AND created_at > :since AND status <> 'FAILED'")
            .bind("id", obligationId).bind("since", since.utc()).map { r, _ -> r.long("n").toInt() }.awaitOne()

    override suspend fun eraseRecipient(obligationId: UUID) { db.sql("UPDATE reminder SET recipient = '' WHERE obligation_id = :id").bind("id", obligationId).fetch().awaitRowsUpdated() }

    override suspend fun lock(obligationId: UUID) {
        db.sql("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended(:key, 0))").bind("key", "reminder:$obligationId").map { _, _ -> true }.awaitOneOrNull()
    }

    private fun Readable.int(name: String): Int? = get(name, Int::class.javaObjectType)
    private fun Readable.rule() = ReminderRule(uuid("org_id"), bool("enabled"), text("days").split(',').map { it.toInt() }, text("reply_to"), text("subject"), text("body"), text("updated_by"), instant("updated_at"))
    private fun Readable.reminder() = Reminder(uuid("id"), uuid("org_id"), uuid("obligation_id"), int("offset_day"), get("due_date", LocalDate::class.java), text("recipient"), text("sent_by"),
        ReminderStatus.valueOf(text("status")), int("attempts")!!, instant("created_at"))
}
