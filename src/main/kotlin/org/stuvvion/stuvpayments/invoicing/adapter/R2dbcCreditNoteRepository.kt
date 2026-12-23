package org.stuvvion.stuvpayments.invoicing.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.invoicing.application.CreditNoteRepository
import org.stuvvion.stuvpayments.invoicing.domain.CreditNote
import org.stuvvion.stuvpayments.invoicing.domain.CreditNoteStatus
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcCreditNoteRepository(private val db: DatabaseClient) : CreditNoteRepository {
    override suspend fun enqueueMissing(now: Instant) {
        db.sql(
            """INSERT INTO credit_note (payment_id, org_id, status, revision, attempts, next_attempt_at, created_at, updated_at)
               SELECT payment_id, org_id, 'PENDING', 0, 0, :now, :now, :now FROM invoice i WHERE status = 'AUTHORIZED' AND refunded_at IS NOT NULL AND credit_note IS NULL
                 AND NOT EXISTS (SELECT 1 FROM credit_note c WHERE c.payment_id = i.payment_id) ON CONFLICT DO NOTHING""",
        ).bind("now", now.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun claimDue(now: Instant, until: Instant): CreditNote? = db.sql(
        """UPDATE credit_note SET next_attempt_at = :until WHERE payment_id =
             (SELECT payment_id FROM credit_note WHERE next_attempt_at <= :now ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING *""",
    ).bind("until", until.utc()).bind("now", now.utc()).map { r, _ -> r.note() }.awaitOneOrNull()

    override suspend fun update(note: CreditNote, at: Instant) {
        db.sql(
            """UPDATE credit_note SET status = :status, request = :request, revision = :revision, external_id = :external, access_key = :access, authorization_number = :number,
                 authorized_at = :authorized, last_error = :error, attempts = :attempts, next_attempt_at = :next, updated_at = :at WHERE payment_id = :payment""",
        ).bind("status", note.status.name).bindOrNull("request", note.request).bind("revision", note.revision).bindOrNull("external", note.externalId).bindOrNull("access", note.accessKey)
            .bindOrNull("number", note.authorizationNumber).bindOrNull("authorized", note.authorizedAt?.utc()).bindOrNull("error", note.lastError).bind("attempts", note.attempts)
            .bindOrNull("next", note.nextAttemptAt?.utc()).bind("at", at.utc()).bind("payment", note.paymentId).fetch().awaitRowsUpdated()
    }

    override suspend fun byPayments(ids: Collection<UUID>): Map<UUID, CreditNote> =
        db.sql("SELECT * FROM credit_note WHERE payment_id = ANY(:ids)").bind("ids", ids.toTypedArray()).map { r, _ -> r.note() }.flow().toList().associateBy { it.paymentId }

    private fun Readable.note() = CreditNote(
        uuid("payment_id"), uuid("org_id"), instant("created_at"), CreditNoteStatus.valueOf(text("status")), textOrNull("request"), get("revision", Int::class.javaObjectType)!!,
        get("external_id", UUID::class.java), textOrNull("access_key"), textOrNull("authorization_number"), instantOrNull("authorized_at"), textOrNull("last_error"),
        get("attempts", Int::class.javaObjectType)!!, instantOrNull("next_attempt_at"),
    )
}
