package org.stuvvion.stuvpayments.collections.api

import java.util.UUID

interface ObligationsApi {
    /** Texto que el cliente acepta al firmar, o null si la deuda no existe en esa organización. */
    suspend fun statement(organizationId: UUID, obligationId: UUID): String?
}
