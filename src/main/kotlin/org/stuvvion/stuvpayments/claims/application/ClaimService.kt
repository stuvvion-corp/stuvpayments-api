package org.stuvvion.stuvpayments.claims.application

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import org.stuvvion.stuvpayments.claims.domain.Claim
import org.stuvvion.stuvpayments.claims.domain.ClaimContent
import org.stuvvion.stuvpayments.claims.domain.ClaimSummary
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.collections.api.PublicCharge
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.shared.application.Mail
import org.stuvvion.stuvpayments.shared.application.MailSender
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException
import org.stuvvion.stuvpayments.shared.domain.ProviderException

interface ClaimRepository {
    suspend fun responseDays(organizationId: UUID): Int?
    suspend fun saveResponseDays(organizationId: UUID, days: Int)
    /** Siguiente número de la organización. Bloquea su contador hasta el fin de la transacción. */
    suspend fun nextNumber(organizationId: UUID, defaultDays: Int): Long
    suspend fun insert(claim: Claim)
    suspend fun byId(organizationId: UUID, id: UUID): Claim?
    /** false si ya tenía respuesta. */
    suspend fun answer(id: UUID, text: String, by: String, at: Instant): Boolean
    /** Sin responder, por vencimiento; o respondidos, del más reciente al más antiguo. */
    suspend fun list(organizationId: UUID, answered: Boolean, limit: Int): List<Claim>
    suspend fun ofObligation(obligationId: UUID): List<Claim>
    suspend fun summary(organizationId: UUID, today: LocalDate, since: Instant): ClaimSummary
    /** Recibidos entre esos días, ambos incluidos. */
    fun export(organizationId: UUID, from: LocalDate, to: LocalDate): Flow<Claim>
    suspend fun contactOf(organizationId: UUID, contact: String): List<UUID>
    suspend fun erase(obligationId: UUID, complete: Boolean)
}

/** [emailed]: la respuesta también salió por correo. Siempre queda en la página del cobro. */
class AnsweredClaim(val claim: Claim, val emailed: Boolean)

/** Libro de reclamos de cada organización, con plazo de respuesta. */
class ClaimService(private val repo: ClaimRepository, private val receivables: ReceivablesApi, private val mail: MailSender, private val tx: TransactionRunner, private val clock: Clock) : PersonalDataHolder {
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)
    fun today(): LocalDate = EcuadorTime.local(now()).toLocalDate()

    suspend fun responseDays(organizationId: UUID): Int = repo.responseDays(organizationId) ?: DEFAULT_DAYS

    /** Vale para los reclamos que se reciban desde ahora. */
    suspend fun saveResponseDays(organizationId: UUID, days: Int) {
        if (days !in 1..30) throw InvalidInputException("responseDays must be 1-30")
        repo.saveResponseDays(organizationId, days)
    }

    suspend fun register(organizationId: UUID, obligationId: UUID, content: ClaimContent, by: String): Claim {
        receivables.brief(organizationId, obligationId) ?: throw NotFoundException("obligation")
        return create(organizationId, obligationId, content, by)
    }

    suspend fun publicCharge(token: String): PublicCharge = receivables.publicCharge(token) ?: throw NotFoundException("obligation")
    suspend fun ofCharge(charge: PublicCharge): List<Claim> = repo.ofObligation(charge.obligationId)
    suspend fun submit(charge: PublicCharge, content: ClaimContent): Claim = create(charge.organizationId, charge.obligationId, content, null)

    private suspend fun create(organizationId: UUID, obligationId: UUID, content: ClaimContent, by: String?): Claim {
        val now = now()
        val today = today()
        val valid = content.validated(today)
        return tx.inTransaction {
            val number = repo.nextNumber(organizationId, DEFAULT_DAYS)
            // El contador bloqueado hace que dos envíos a la vez no superen el límite.
            if (by == null && repo.ofObligation(obligationId).count { it.answeredAt == null } >= MAX_OPEN) throw ConflictException("too many open claims")
            Claim(UUID.randomUUID(), organizationId, number, obligationId, valid, by, now, today.plusDays(responseDays(organizationId).toLong())).also { repo.insert(it) }
        }
    }

    suspend fun list(organizationId: UUID, answered: Boolean, limit: Int): List<Claim> = repo.list(organizationId, answered, limit.coerceIn(1, 200))
    suspend fun ofObligation(organizationId: UUID, obligationId: UUID): List<Claim> = repo.ofObligation(obligationId).filter { it.organizationId == organizationId }
    suspend fun summary(organizationId: UUID): ClaimSummary = repo.summary(organizationId, today(), now().minus(Duration.ofDays(30)))

    fun export(organizationId: UUID, from: LocalDate, to: LocalDate): Flow<Claim> { EcuadorTime.requireRange(from, to); return repo.export(organizationId, from, to) }

    /** Una sola respuesta por reclamo. Si dejó un correo, también se le envía. */
    suspend fun answer(organizationId: UUID, id: UUID, text: String, by: String, replyTo: String?): AnsweredClaim {
        val clean = ClaimContent.text("answer", text, 10, 2000, true)
        val c = repo.byId(organizationId, id) ?: throw NotFoundException("claim")
        val now = now()
        if (!repo.answer(id, clean, by, now)) throw ConflictException("the claim is already answered")
        return AnsweredClaim(c.copy(answer = clean, answeredBy = by, answeredAt = now), notify(c, clean, replyTo))
    }

    private suspend fun notify(c: Claim, answer: String, replyTo: String?): Boolean {
        if (!mail.configured || !EMAIL.matches(c.content.contact)) return false
        val merchant = receivables.merchant(c.organizationId)
        return try {
            mail.send(c.id, Mail(merchant, replyTo, c.content.contact, "Respuesta a tu reclamo ${c.label}", "Hola ${c.content.claimant}:\n\n$answer\n\n$merchant"))
            true
        } catch (_: ProviderException) { false }
    }

    override suspend fun holding(organizationId: UUID, identifier: String): List<UUID> = repo.contactOf(organizationId, identifier)
    /** Sin el contacto no se le podría responder. */
    override suspend fun unresolved(obligationId: UUID): Boolean = repo.ofObligation(obligationId).any { it.answeredAt == null }
    override suspend fun erase(obligationId: UUID, complete: Boolean) = repo.erase(obligationId, complete)

    companion object {
        /** Plazo que el art. 33 del Reglamento a la Ley de Defensa del Consumidor fija para servicios públicos domiciliarios; para los demás no hay uno general. */
        const val DEFAULT_DAYS = 15
        const val MAX_OPEN = 3
        private val EMAIL = Regex("^[^\\s@,;<>]+@[^\\s@,;<>]+\\.[^\\s@,;<>]+$")
    }
}
