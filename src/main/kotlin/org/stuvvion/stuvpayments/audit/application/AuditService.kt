package org.stuvvion.stuvpayments.audit.application

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import org.stuvvion.stuvpayments.access.api.MemberAccessApi
import org.stuvvion.stuvpayments.audit.domain.AuditEvent
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.ForbiddenOperationException

interface AuditRepository {
    /** El identificador lo asigna la base. */
    suspend fun insert(event: AuditEvent)
    /** De lo más reciente a lo más antiguo. */
    suspend fun page(organizationId: UUID, before: Long?, limit: Int): List<AuditEvent>
    fun between(organizationId: UUID, from: Instant, until: Instant): Flow<AuditEvent>
}

/** La bitácora la leen el propietario y las personas de solo lectura. */
class AuditService(private val repo: AuditRepository, private val members: MemberAccessApi, private val clock: Clock) {
    suspend fun record(organizationId: UUID, actor: String, email: String?, ip: String, action: String, target: String, status: Int) =
        repo.insert(AuditEvent(0, organizationId, clock.instant().truncatedTo(ChronoUnit.MICROS), actor, email, ip.take(100), action.take(200), target.take(500), status))

    suspend fun page(organizationId: UUID, reader: String, owner: Boolean, before: Long?, limit: Int): List<AuditEvent> {
        authorize(organizationId, reader, owner)
        return repo.page(organizationId, before, limit.coerceIn(1, 200))
    }

    /** Días de Ecuador, ambos incluidos. */
    suspend fun export(organizationId: UUID, reader: String, owner: Boolean, from: LocalDate, to: LocalDate): Flow<AuditEvent> {
        authorize(organizationId, reader, owner)
        EcuadorTime.requireRange(from, to)
        return repo.between(organizationId, EcuadorTime.startOf(from), EcuadorTime.startOf(to.plusDays(1)))
    }

    internal suspend fun authorize(organizationId: UUID, reader: String, owner: Boolean) {
        if (!owner && !members.readOnly(organizationId, reader)) throw ForbiddenOperationException("owner or read-only role required")
    }
}
