package org.stuvvion.stuvpayments.accounts.domain

import java.time.Instant
import java.util.UUID

enum class NuveiEnvironment { TEST, LIVE }

/** Afiliación del cliente a Nuvei. [displayName] es el nombre que ve quien paga. [appKeyCipher] está cifrada. */
data class NuveiAccount(
    val id: UUID, val organizationId: UUID, val displayName: String, val environment: NuveiEnvironment,
    val appCode: String, val appKeyCipher: String, val enabled: Boolean, val updatedAt: Instant,
)
