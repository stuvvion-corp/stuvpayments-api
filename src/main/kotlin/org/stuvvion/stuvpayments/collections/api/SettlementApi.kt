package org.stuvvion.stuvpayments.collections.api

import java.time.Instant
import java.util.UUID

enum class SettlementResult { MATCHED, UNKNOWN_PAYMENT, ALREADY_SETTLED, AMOUNT_MISMATCH, PAYMENT_REVERSED }

interface SettlementApi {
    /** Cruza un abono con su pago, dentro de la transacción de quien llama. Las diferencias quedan en la bandeja. */
    suspend fun settle(organizationId: UUID, providerTx: String, grossCents: Long, netCents: Long, at: Instant): SettlementResult
}
