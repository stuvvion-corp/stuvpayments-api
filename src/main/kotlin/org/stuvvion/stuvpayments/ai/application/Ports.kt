package org.stuvvion.stuvpayments.ai.application

import java.time.Instant
import java.util.UUID
import org.stuvvion.stuvpayments.ai.domain.AiCall
import org.stuvvion.stuvpayments.ai.domain.AiUsage

class ModelReply(val text: String, val inputTokens: Long, val outputTokens: Long)

interface TextModel {
    val id: String
    /** @throws org.stuvvion.stuvpayments.shared.domain.AiUnavailableException */
    suspend fun complete(system: String, user: String, maxTokens: Int, temperature: Float): ModelReply
}

/** El plan de cada organización, que se define y se cobra en Management. */
interface AiPlan {
    /** Tokens de IA por mes. 0: su plan no incluye IA. @throws org.stuvvion.stuvpayments.shared.domain.AiUnavailableException si no se puede saber. */
    suspend fun monthlyTokens(organizationId: UUID): Long
}

/** Envío del consumo a Management, que es quien lo mide y lo factura. */
interface UsageSink {
    val configured: Boolean
    /** Devuelve los que no hay que volver a enviar. */
    suspend fun report(usage: List<AiUsage>): List<UUID>
}

interface TokenRepository {
    /** Serializa las reservas de una organización hasta el fin de la transacción. */
    suspend fun lock(organizationId: UUID)
    /** Tokens gastados por consultas terminadas desde [since]. */
    suspend fun used(organizationId: UUID, since: Instant): Long
    /** Tokens apartados por consultas en curso, empezadas después de [since]. */
    suspend fun reserved(organizationId: UUID, since: Instant): Long
    suspend fun insertCall(call: AiCall)
    /** Con [reply] null, la consulta falló. false si ya estaba cerrada. */
    suspend fun finishCall(id: UUID, reply: ModelReply?, at: Instant): Boolean
    suspend fun unreported(limit: Int): List<AiUsage>
    suspend fun markReported(ids: List<UUID>, at: Instant)
}
