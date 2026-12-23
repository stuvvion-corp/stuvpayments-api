package org.stuvvion.stuvpayments.ai.adapter

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOne
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.ai.application.ModelReply
import org.stuvvion.stuvpayments.ai.application.TokenRepository
import org.stuvvion.stuvpayments.ai.domain.AiCall
import org.stuvvion.stuvpayments.ai.domain.AiOperation
import org.stuvvion.stuvpayments.ai.domain.EntryKind
import org.stuvvion.stuvpayments.ai.domain.TokenEntry
import org.stuvvion.stuvpayments.ai.domain.TokenPurchase
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcTokenRepository(private val db: DatabaseClient) : TokenRepository {
    override suspend fun insertPurchase(p: TokenPurchase) {
        db.sql("INSERT INTO ai_token_purchase (obligation_id, org_id, tokens, created_by, created_at) VALUES (:id, :org, :tokens, :by, :at) ON CONFLICT DO NOTHING")
            .bind("id", p.obligationId).bind("org", p.organizationId).bind("tokens", p.tokens).bind("by", p.by).bind("at", p.at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun purchase(obligationId: UUID): TokenPurchase? = db.sql("SELECT * FROM ai_token_purchase WHERE obligation_id = :id").bind("id", obligationId)
        .map { r, _ -> TokenPurchase(r.uuid("obligation_id"), r.uuid("org_id"), r.long("tokens"), r.text("created_by"), r.instant("created_at")) }.awaitOneOrNull()

    override suspend fun lock(organizationId: UUID) {
        db.sql("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended(:key, 0))").bind("key", "ai:$organizationId").map { _, _ -> true }.awaitOneOrNull()
    }

    override suspend fun balance(organizationId: UUID): Long =
        db.sql("SELECT coalesce(sum(delta), 0)::bigint AS n FROM ai_token_entry WHERE org_id = :org").bind("org", organizationId).map { r, _ -> r.long("n") }.awaitOne()

    override suspend fun reserved(organizationId: UUID, since: Instant): Long =
        db.sql("SELECT coalesce(sum(reserved), 0)::bigint AS n FROM ai_call WHERE org_id = :org AND status = 'RESERVED' AND created_at > :since")
            .bind("org", organizationId).bind("since", since.utc()).map { r, _ -> r.long("n") }.awaitOne()

    override suspend fun insertCall(call: AiCall) {
        db.sql("INSERT INTO ai_call (id, org_id, actor, operation, model, reserved, status, created_at) VALUES (:id, :org, :actor, :op, :model, :reserved, 'RESERVED', :at)")
            .bind("id", call.id).bind("org", call.organizationId).bind("actor", call.actor).bind("op", call.operation.name).bind("model", call.model).bind("reserved", call.reserved)
            .bind("at", call.at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun finishCall(id: UUID, reply: ModelReply?, at: Instant): Boolean =
        db.sql("UPDATE ai_call SET status = :status, input_tokens = :input, output_tokens = :output, finished_at = :at WHERE id = :id AND status = 'RESERVED'")
            .bind("status", if (reply == null) "FAILED" else "DONE").bindOrNull("input", reply?.inputTokens).bindOrNull("output", reply?.outputTokens).bind("at", at.utc()).bind("id", id)
            .fetch().awaitRowsUpdated() == 1L

    override suspend fun insertEntry(organizationId: UUID, kind: EntryKind, sourceId: UUID, delta: Long, at: Instant) {
        db.sql("INSERT INTO ai_token_entry (id, org_id, kind, source_id, delta, created_at) VALUES (:id, :org, :kind, :source, :delta, :at) ON CONFLICT (kind, source_id) DO NOTHING")
            .bind("id", UUID.randomUUID()).bind("org", organizationId).bind("kind", kind.name).bind("source", sourceId).bind("delta", delta).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun entries(organizationId: UUID, limit: Int): List<TokenEntry> = db.sql(
        """SELECT e.kind, e.delta, e.created_at, c.operation, coalesce(c.actor, p.created_by) AS actor FROM ai_token_entry e
           LEFT JOIN ai_call c ON e.kind = 'USAGE' AND c.id = e.source_id LEFT JOIN ai_token_purchase p ON e.kind <> 'USAGE' AND p.obligation_id = e.source_id
           WHERE e.org_id = :org ORDER BY e.created_at DESC, e.id LIMIT :limit""",
    ).bind("org", organizationId).bind("limit", limit).map { r, _ ->
        TokenEntry(EntryKind.valueOf(r.text("kind")), r.long("delta"), r.instant("created_at"), r.textOrNull("operation")?.let(AiOperation::valueOf), r.textOrNull("actor"))
    }.flow().toList()
}
