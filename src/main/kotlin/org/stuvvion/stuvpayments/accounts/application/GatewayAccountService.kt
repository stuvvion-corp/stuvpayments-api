package org.stuvvion.stuvpayments.accounts.application

import java.net.URI
import java.time.Clock
import java.util.UUID
import kotlinx.serialization.json.Json
import org.stuvvion.stuvpayments.accounts.api.GatewayAccountsApi
import org.stuvvion.stuvpayments.accounts.api.GatewayCredentials
import org.stuvvion.stuvpayments.accounts.domain.FieldKind
import org.stuvvion.stuvpayments.accounts.domain.GatewayAccount
import org.stuvvion.stuvpayments.accounts.domain.GatewayEnvironment
import org.stuvvion.stuvpayments.accounts.domain.GatewayType
import org.stuvvion.stuvpayments.shared.application.SecretCipher
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

interface GatewayAccountRepository {
    suspend fun list(organizationId: UUID): List<GatewayAccount>
    suspend fun findById(id: UUID): GatewayAccount?
    /** Conserva el id existente: está en la URL de avisos que la pasarela tiene registrada. Si queda activa, apaga las demás. */
    suspend fun save(account: GatewayAccount): GatewayAccount
}

/** [values]: campos de [GatewayType]. Un secreto vacío conserva el guardado. */
class GatewayAccountInput(val displayName: String, val environment: GatewayEnvironment, val values: Map<String, String?>, val enabled: Boolean)

class GatewayAccountService(private val repo: GatewayAccountRepository, private val cipher: SecretCipher, private val tx: TransactionRunner, private val clock: Clock) : GatewayAccountsApi {

    suspend fun accounts(organizationId: UUID): List<GatewayAccount> = repo.list(organizationId)
    suspend fun account(organizationId: UUID, provider: String): GatewayAccount? = repo.list(organizationId).firstOrNull { it.provider == provider }

    suspend fun save(organizationId: UUID, type: GatewayType, input: GatewayAccountInput): GatewayAccount {
        val name = input.displayName.trim()
        if (name.length !in 2..100) throw InvalidInputException("displayName must have 2-100 characters")
        val current = account(organizationId, type.provider)
        val context = context(organizationId, type.provider)
        val given = input.values.mapValues { it.value?.trim().orEmpty() }.filterValues { it.isNotEmpty() }
        given.values.forEach(::check)
        val public = type.fields.single { it.kind == FieldKind.PUBLIC }
        val secret = type.fields.single { it.kind == FieldKind.SECRET }
        val code = given[public.name] ?: throw InvalidInputException("${public.name} is required")
        // Una clave guardada solo vale para la misma cuenta y el mismo ambiente.
        val same = current?.takeIf { it.publicKey == code && it.environment == input.environment }
        val stored = same?.extraCipher?.let { extra(cipher.decrypt(it, context)) }.orEmpty()
        val extras = type.fields.filter { it.kind == FieldKind.EXTRA }.associate { f ->
            f.name to (given[f.name] ?: stored[f.name] ?: throw InvalidInputException("${f.name} is required"))
        }
        extras["baseUrl"]?.let(::checkHost)
        val secretCipher = given[secret.name]?.let { cipher.encrypt(it, context) } ?: same?.secretCipher ?: throw InvalidInputException("${secret.name} is required")
        val account = GatewayAccount(
                current?.id ?: idFor(organizationId, type.provider), organizationId, type.provider, name, input.environment, code, secretCipher,
                extras.takeIf { it.isNotEmpty() }?.let { cipher.encrypt(Json.encodeToString(it), context) }, input.enabled, clock.instant(),
        )
        return tx.inTransaction { repo.save(account) }
    }

    /** Identificador de la cuenta antes de guardarla: PayPal y Stripe piden registrar la dirección de avisos para darte la clave que se guarda aquí. */
    fun idFor(organizationId: UUID, provider: String): UUID = UUID.nameUUIDFromBytes("gateway:$organizationId:$provider".toByteArray())

    override suspend fun active(organizationId: UUID): GatewayCredentials? = repo.list(organizationId).firstOrNull { it.enabled }?.open()
    override suspend fun byId(accountId: UUID): GatewayCredentials? = repo.findById(accountId)?.open()
    override suspend fun displayName(organizationId: UUID): String? = repo.list(organizationId).let { all -> (all.firstOrNull { it.enabled } ?: all.firstOrNull())?.displayName }

    /** Valores que se pueden volver a mostrar: ni la clave ni los datos ocultos. */
    fun visibleValues(account: GatewayAccount): Map<String, String> {
        val type = GatewayType.of(account.provider) ?: return emptyMap()
        val extras = account.extraCipher?.let { extra(cipher.decrypt(it, context(account.organizationId, account.provider))) }.orEmpty()
        return type.fields.filter { !it.hidden }.associate { f -> f.name to if (f.kind == FieldKind.PUBLIC) account.publicKey else extras[f.name].orEmpty() }
    }

    private fun GatewayAccount.open(): GatewayCredentials {
        val context = context(organizationId, provider)
        return GatewayCredentials(
            id, organizationId, provider, displayName, environment == GatewayEnvironment.LIVE, publicKey, cipher.decrypt(secretCipher, context),
            extraCipher?.let { extra(cipher.decrypt(it, context)) }.orEmpty(),
        )
    }

    private fun extra(json: String): Map<String, String> = Json.decodeFromString(json)
    /** El de Nuvei es el que ya usaban las claves guardadas. */
    private fun context(organizationId: UUID, provider: String) = "$provider:$organizationId"

    private fun check(v: String) {
        if (v.length > 300 || v.any { it.isWhitespace() || it.isISOControl() }) throw InvalidInputException("invalid credential format")
    }

    /** La dirección la escribe el cliente y el servidor llama a ella: solo dominios de PlacetoPay. */
    private fun checkHost(url: String) {
        val u = runCatching { URI.create(url) }.getOrNull()
        val host = u?.host.orEmpty().lowercase()
        if (u?.scheme != "https" || u.userInfo != null || u.port != -1 || PLACETOPAY_HOSTS.none { host == it || host.endsWith(".$it") }) {
            throw InvalidInputException("baseUrl must be an https PlacetoPay address")
        }
    }

    private companion object { val PLACETOPAY_HOSTS = listOf("placetopay.com", "placetopay.ec") }
}
