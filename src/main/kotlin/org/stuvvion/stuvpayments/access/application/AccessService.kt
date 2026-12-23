package org.stuvvion.stuvpayments.access.application

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.access.api.MemberAccessApi
import org.stuvvion.stuvpayments.access.domain.AccessSchedule
import org.stuvvion.stuvpayments.access.domain.AccessWindow
import org.stuvvion.stuvpayments.access.domain.MemberMark
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

interface AccessRepository {
    /** La regla de la persona o, si no tiene, la general. */
    suspend fun effective(organizationId: UUID, userId: String): AccessSchedule?
    suspend fun all(organizationId: UUID): List<AccessSchedule>
    suspend fun save(schedule: AccessSchedule)
    suspend fun remove(organizationId: UUID, userId: String?, by: String, at: Instant)
    suspend fun has(organizationId: UUID, userId: String, mark: MemberMark): Boolean
    suspend fun marked(organizationId: UUID, mark: MemberMark): List<String>
    suspend fun mark(organizationId: UUID, userId: String, mark: MemberMark, on: Boolean, by: String, at: Instant)
}

class AccessService(private val repo: AccessRepository, private val clock: Clock) : MemberAccessApi {
    suspend fun effective(organizationId: UUID, userId: String): AccessSchedule? = repo.effective(organizationId, userId)
    suspend fun allowed(organizationId: UUID, userId: String): Boolean = repo.effective(organizationId, userId)?.allows(clock.instant()) ?: true
    suspend fun all(organizationId: UUID): List<AccessSchedule> = repo.all(organizationId)

    override suspend fun readOnly(organizationId: UUID, userId: String): Boolean = has(organizationId, userId, MemberMark.READ_ONLY)
    suspend fun has(organizationId: UUID, userId: String, mark: MemberMark): Boolean = repo.has(organizationId, userId, mark)
    suspend fun marked(organizationId: UUID, mark: MemberMark): List<String> = repo.marked(organizationId, mark)
    suspend fun mark(organizationId: UUID, userId: String, mark: MemberMark, on: Boolean, by: String) {
        if (userId.isBlank() || userId.length > 100) throw InvalidInputException("userId is not valid")
        repo.mark(organizationId, userId, mark, on, by, clock.instant().truncatedTo(ChronoUnit.MICROS))
    }

    /** Sin regla propia, a la persona se le aplica la general; sin regla general no hay restricción. */
    suspend fun remove(organizationId: UUID, userId: String?, by: String) = repo.remove(organizationId, userId, by, clock.instant().truncatedTo(ChronoUnit.MICROS))

    suspend fun save(organizationId: UUID, userId: String?, zone: String, windows: List<AccessWindow>, by: String): AccessSchedule {
        val zoneId = runCatching { ZoneId.of(zone) }.getOrNull() ?: throw InvalidInputException("timeZone is not valid")
        if (userId != null && (userId.isBlank() || userId == "*" || userId.length > 100)) throw InvalidInputException("userId is not valid")
        if (windows.size > 50 || windows.any { it.from >= it.to }) throw InvalidInputException("each window must end after it starts")
        return AccessSchedule(organizationId, userId, zoneId, windows.sortedWith(compareBy({ it.day }, { it.from })), by, clock.instant().truncatedTo(ChronoUnit.MICROS)).also { repo.save(it) }
    }
}
