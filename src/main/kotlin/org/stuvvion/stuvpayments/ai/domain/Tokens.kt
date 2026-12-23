package org.stuvvion.stuvpayments.ai.domain

import java.time.Instant
import java.util.UUID

enum class AiOperation { EXPLAIN_INCIDENT, DRAFT_REMINDER, ASK }
data class AiCall(val id: UUID, val organizationId: UUID, val actor: String, val operation: AiOperation, val model: String, val reserved: Long, val at: Instant)

/** Lo que gastó una consulta terminada. */
data class AiUsage(val id: UUID, val organizationId: UUID, val tokens: Long, val at: Instant)
