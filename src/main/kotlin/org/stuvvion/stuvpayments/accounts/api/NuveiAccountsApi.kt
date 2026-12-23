package org.stuvvion.stuvpayments.accounts.api

import java.util.UUID

/** Credenciales descifradas, solo en memoria. No es data class para que la clave no salga en un toString. */
class NuveiCredentials(val organizationId: UUID, val displayName: String, val live: Boolean, val appCode: String, val appKey: String)

interface NuveiAccountsApi {
    /** Cuenta activa con la que cobrar, o null si el cliente no la configuró o la apagó. */
    suspend fun active(organizationId: UUID): NuveiCredentials?

    /** Cuenta que recibe un aviso. También si está apagada: puede haber pagos en curso. */
    suspend fun byId(accountId: UUID): NuveiCredentials?
    suspend fun displayName(organizationId: UUID): String?
}
