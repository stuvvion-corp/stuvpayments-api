package org.stuvvion.stuvpayments.collections.api

import java.math.BigDecimal
import java.util.UUID

data class NewCharge(val reference: String, val payerName: String, val payerEmail: String, val concept: String, val amountCents: Long, val vatPercent: BigDecimal, val buyer: Buyer?)

/** [publicToken]: el de su página de pago, `/p/{publicToken}`. */
data class OpenedCharge(val id: UUID, val publicToken: String)

interface ObligationsApi {
    /** Texto que el cliente acepta al firmar, o null si la deuda no existe en esa organización. */
    suspend fun statement(organizationId: UUID, obligationId: UUID): String?

    /** Crea un cobro; repetirlo con la misma [key] y los mismos datos devuelve el mismo. */
    suspend fun openCharge(organizationId: UUID, key: String, charge: NewCharge): OpenedCharge
    suspend fun requiresBuyer(organizationId: UUID): Boolean
    suspend fun privacyUrl(organizationId: UUID): String
    /** Anula el cobro si sigue pendiente. false si ya se pagó. */
    suspend fun cancelUnpaid(organizationId: UUID, obligationId: UUID): Boolean
}
