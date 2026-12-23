package org.stuvvion.stuvpayments.shared.adapter

import java.util.UUID
import org.springframework.security.authentication.AbstractAuthenticationToken

/** Un sistema de la organización, identificado por su clave de API. Nunca es propietario. */
class ApiKeyAuthentication(val organizationId: UUID, private val keyName: String, val canRecordPayments: Boolean) : AbstractAuthenticationToken(emptyList()) {
    init { isAuthenticated = true }
    override fun getCredentials(): Any? = null
    override fun getPrincipal(): Any = "API: $keyName"
}
