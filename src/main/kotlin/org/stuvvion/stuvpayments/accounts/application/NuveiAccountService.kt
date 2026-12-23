package org.stuvvion.stuvpayments.accounts.application

import java.time.Clock
import java.util.UUID
import org.stuvvion.stuvpayments.accounts.api.NuveiAccountsApi
import org.stuvvion.stuvpayments.accounts.api.NuveiCredentials
import org.stuvvion.stuvpayments.accounts.domain.NuveiAccount
import org.stuvvion.stuvpayments.accounts.domain.NuveiEnvironment
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

interface NuveiAccountRepository {
    suspend fun find(organizationId: UUID): NuveiAccount?
    suspend fun findById(id: UUID): NuveiAccount?
    /** Conserva el id existente: está en la URL de avisos que Nuvei tiene registrada. */
    suspend fun save(account: NuveiAccount): NuveiAccount
}

/** Cifrado con clave externa a la base. [context] ata el valor a su dueño: copiado a otra organización no se descifra. */
interface SecretCipher {
    fun encrypt(plain: String, context: String): String
    fun decrypt(cipher: String, context: String): String
}

class NuveiAccountInput(val displayName: String, val environment: NuveiEnvironment, val appCode: String, val appKey: String?, val enabled: Boolean)

class NuveiAccountService(private val repo: NuveiAccountRepository, private val cipher: SecretCipher, private val clock: Clock) : NuveiAccountsApi {

    suspend fun account(organizationId: UUID): NuveiAccount? = repo.find(organizationId)

    suspend fun save(organizationId: UUID, input: NuveiAccountInput): NuveiAccount {
        val name = input.displayName.trim()
        if (name.length !in 2..100) throw InvalidInputException("displayName must have 2-100 characters")
        val current = repo.find(organizationId)
        val code = credential(input.appCode)
        val key = input.appKey?.trim()?.ifEmpty { null }
        val sameAccount = current != null && current.appCode == code && current.environment == input.environment
        if (key == null && !sameAccount) throw InvalidInputException("appKey is required")
        return repo.save(
            NuveiAccount(
                current?.id ?: UUID.randomUUID(), organizationId, name, input.environment, code,
                key?.let { cipher.encrypt(credential(it), context(organizationId)) } ?: current!!.appKeyCipher, input.enabled, clock.instant(),
            ),
        )
    }

    override suspend fun active(organizationId: UUID): NuveiCredentials? = repo.find(organizationId)?.takeIf { it.enabled }?.open()
    override suspend fun byId(accountId: UUID): NuveiCredentials? = repo.findById(accountId)?.open()
    override suspend fun displayName(organizationId: UUID): String? = repo.find(organizationId)?.displayName

    private fun NuveiAccount.open() = NuveiCredentials(organizationId, displayName, environment == NuveiEnvironment.LIVE, appCode, cipher.decrypt(appKeyCipher, context(organizationId)))
    private fun context(organizationId: UUID) = "nuvei:$organizationId"
    private fun credential(v: String) =
        v.trim().also { if (it.isEmpty() || it.length > 200 || it.any { c -> c.isWhitespace() || c.isISOControl() }) throw InvalidInputException("invalid credential format") }
}
