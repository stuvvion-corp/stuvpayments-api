package org.stuvvion.stuvpayments.ai.domain

import java.time.Instant
import java.util.UUID

/** Paquete a la venta. [amountCents]: precio final, con IVA. */
data class TokenPackage(val tokens: Long, val amountCents: Long) {
    companion object {
        /** "tokens:centavos" separados por coma. Vacío: no se venden. */
        fun parse(text: String): List<TokenPackage> = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { item ->
            val parts = item.split(':').map { it.trim().toLongOrNull() }
            require(parts.size == 2 && parts.all { it != null && it > 0 }) { "invalid AI package '$item': expected tokens:cents" }
            TokenPackage(parts[0]!!, parts[1]!!)
        }.also { require(it.distinctBy { p -> p.tokens }.size == it.size) { "two AI packages have the same tokens" } }.sortedBy { it.tokens }
    }
}

enum class EntryKind { PURCHASE, REFUND, USAGE }
/** [operation]: qué se pidió a la IA, solo en los consumos. */
data class TokenEntry(val kind: EntryKind, val delta: Long, val at: Instant, val operation: AiOperation?, val actor: String?)
data class TokenPurchase(val obligationId: UUID, val organizationId: UUID, val tokens: Long, val by: String, val at: Instant)

enum class AiOperation { EXPLAIN_INCIDENT, DRAFT_REMINDER, ASK }
data class AiCall(val id: UUID, val organizationId: UUID, val actor: String, val operation: AiOperation, val model: String, val reserved: Long, val at: Instant)
