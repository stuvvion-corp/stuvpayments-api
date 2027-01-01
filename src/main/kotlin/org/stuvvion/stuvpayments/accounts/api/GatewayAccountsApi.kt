package org.stuvvion.stuvpayments.accounts.api

import java.util.UUID

/** Credenciales descifradas, solo en memoria. No es data class para que la clave no salga en un toString. */
class GatewayCredentials(
    val accountId: UUID, val organizationId: UUID, val provider: String, val displayName: String, val live: Boolean,
    val publicKey: String, val secret: String, val extra: Map<String, String> = emptyMap(),
)

interface GatewayAccountsApi {
    /** Cuenta con la que se cobra ahora, o null si el cliente no configuró ninguna o las apagó. */
    suspend fun active(organizationId: UUID): GatewayCredentials?

    /** Cuenta que cobró o que recibe un aviso. También si está apagada: puede haber pagos en curso. */
    suspend fun byId(accountId: UUID): GatewayCredentials?
    suspend fun displayName(organizationId: UUID): String?
}
