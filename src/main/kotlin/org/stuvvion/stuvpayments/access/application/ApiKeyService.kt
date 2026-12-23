package org.stuvvion.stuvpayments.access.application

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import org.stuvvion.stuvpayments.access.domain.ApiKey
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

interface ApiKeyRepository {
    suspend fun insert(key: ApiKey, hash: String)
    /** null si no existe o está revocada. */
    suspend fun active(hash: String): ApiKey?
    suspend fun all(organizationId: UUID): List<ApiKey>
    suspend fun revoke(organizationId: UUID, id: UUID, at: Instant): Boolean
}

class NewApiKey(val key: ApiKey, val secret: String)

class ApiKeyService(private val repo: ApiKeyRepository, private val clock: Clock) {
    private val random = SecureRandom()
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    /** El secreto se entrega una sola vez. */
    suspend fun create(organizationId: UUID, name: String, canRecordPayments: Boolean, by: String): NewApiKey {
        val clean = name.trim()
        if (clean.length !in 3..60 || clean.any { it.isISOControl() }) throw InvalidInputException("name must have 3-60 characters")
        if (repo.all(organizationId).count { it.revokedAt == null } >= MAX_ACTIVE) throw ConflictException("too many active API keys")
        val secret = PREFIX + ByteArray(32).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val key = ApiKey(UUID.randomUUID(), organizationId, clean, secret.take(PREFIX.length + 6), by, now(), null, canRecordPayments)
        repo.insert(key, hash(secret))
        return NewApiKey(key, secret)
    }

    suspend fun authenticate(secret: String): ApiKey? = if (secret.startsWith(PREFIX) && secret.length <= 100) repo.active(hash(secret)) else null
    suspend fun all(organizationId: UUID): List<ApiKey> = repo.all(organizationId)
    suspend fun revoke(organizationId: UUID, id: UUID) { if (!repo.revoke(organizationId, id, now())) throw NotFoundException("active API key") }

    /** La clave tiene 256 bits aleatorios: basta un resumen simple, sin el coste de uno para contraseñas. */
    private fun hash(secret: String) = MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val PREFIX = "stpv_"
        const val MAX_ACTIVE = 10
    }
}
