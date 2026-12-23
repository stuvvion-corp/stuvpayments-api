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
import org.stuvvion.stuvpayments.ai.domain.AiUsage
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcTokenRepository(private val db: DatabaseClient) : TokenRepository {
    override suspend fun lock(organizationId: UUID) {
        db.sql("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended(:key, 0))").bind("key", "ai:$organizationId").map { _, _ -> true }.awaitOneOrNull()
    }

    override suspend fun used(organizationId: UUID, since: Instant): Long =
        db.sql("SELECT coalesce(sum(input_tokens + output_tokens), 0)::bigint AS n FROM ai_call WHERE org_id = :org AND status = 'DONE' AND finished_at >= :since")
            .bind("org", organizationId).bind("since", since.utc()).map { r, _ -> r.long("n") }.awaitOne()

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

    override suspend fun unreported(limit: Int): List<AiUsage> =
        db.sql("SELECT id, org_id, input_tokens + output_tokens AS tokens, finished_at FROM ai_call WHERE status = 'DONE' AND reported_at IS NULL AND input_tokens + output_tokens > 0 ORDER BY finished_at LIMIT :limit")
            .bind("limit", limit).map { r, _ -> AiUsage(r.uuid("id"), r.uuid("org_id"), r.long("tokens"), r.instant("finished_at")) }.flow().toList()

    override suspend fun markReported(ids: List<UUID>, at: Instant) {
        db.sql("UPDATE ai_call SET reported_at = :at WHERE id IN (:ids)").bind("at", at.utc()).bind("ids", ids).fetch().awaitRowsUpdated()
    }
}
