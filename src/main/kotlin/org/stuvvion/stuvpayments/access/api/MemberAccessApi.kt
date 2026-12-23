package org.stuvvion.stuvpayments.access.api

import java.util.UUID

interface MemberAccessApi {
    /** Persona que solo consulta, por ejemplo un auditor. */
    suspend fun readOnly(organizationId: UUID, userId: String): Boolean
}
