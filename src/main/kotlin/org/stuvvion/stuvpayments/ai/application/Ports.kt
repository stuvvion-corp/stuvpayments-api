package org.stuvvion.stuvpayments.ai.application

import java.time.Instant
import java.util.UUID
import org.stuvvion.stuvpayments.ai.domain.AiCall
import org.stuvvion.stuvpayments.ai.domain.EntryKind
import org.stuvvion.stuvpayments.ai.domain.TokenEntry
import org.stuvvion.stuvpayments.ai.domain.TokenPurchase

class ModelReply(val text: String, val inputTokens: Long, val outputTokens: Long)

interface TextModel {
    val id: String
    /** @throws org.stuvvion.stuvpayments.shared.domain.AiUnavailableException */
    suspend fun complete(system: String, user: String, maxTokens: Int, temperature: Float): ModelReply
}

interface TokenRepository {
    suspend fun insertPurchase(p: TokenPurchase)
    suspend fun purchase(obligationId: UUID): TokenPurchase?
    /** Serializa las reservas de una organización hasta el fin de la transacción. */
    suspend fun lock(organizationId: UUID)
    suspend fun balance(organizationId: UUID): Long
    /** Tokens apartados por consultas en curso, empezadas después de [since]. */
    suspend fun reserved(organizationId: UUID, since: Instant): Long
    suspend fun insertCall(call: AiCall)
    /** Con [reply] null, la consulta falló. false si ya estaba cerrada. */
    suspend fun finishCall(id: UUID, reply: ModelReply?, at: Instant): Boolean
    /** Idempotente por tipo y origen. */
    suspend fun insertEntry(organizationId: UUID, kind: EntryKind, sourceId: UUID, delta: Long, at: Instant)
    suspend fun entries(organizationId: UUID, limit: Int): List<TokenEntry>
}
