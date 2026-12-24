package org.stuvvion.stuvpayments.collections.application

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.OwnRecords
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

/** Cobro de una persona. [lastMovement]: día de su último pago o devolución, o null si nunca tuvo. */
class PersonalRecord(val obligationId: UUID, val pending: Boolean, val lastMovement: LocalDate?)

interface PersonalDataRepository {
    /** Cobros sin eliminar con ese correo o ese número de identificación, más los de [also]. Bloquea las filas si hay transacción. */
    suspend fun find(organizationId: UUID, identifier: String, also: Collection<UUID>): List<PersonalRecord>
    suspend fun eraseAll(obligationId: UUID, at: Instant)
    suspend fun eraseContact(obligationId: UUID, eraseOn: LocalDate)
    /** Cobros cuya fecha de conservación ya pasó. */
    suspend fun due(today: LocalDate, limit: Int): List<UUID>
}

/** [erased]: se eliminan ya. [retained]: tuvieron pagos y se conservan hasta [retainedUntil], sin el correo. [pending]: todavía se deben o tienen algo sin resolver, como un reclamo, y no se tocan. */
data class ErasureSummary(val erased: Int, val retained: Int, val pending: Int, val retainedUntil: LocalDate?, val otherErased: Int = 0, val otherRetained: Int = 0)

/**
 * Derecho de eliminación (Ley Orgánica de Protección de Datos Personales, art. 15). Lo que respalda un pago se conserva siete años (art. 41 del Reglamento de
 * Comprobantes de Venta, y excepción de obligación legal del art. 18 de la ley); después se elimina solo.
 */
class PersonalDataService(private val repo: PersonalDataRepository, private val holders: List<PersonalDataHolder>, private val tx: TransactionRunner, private val clock: Clock) {
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    /** Lo que haría [erase], sin hacerlo. */
    suspend fun preview(organizationId: UUID, identifier: String): ErasureSummary =
        clean(identifier).let { summary(find(organizationId, it)).plus(own(organizationId, it, false)) }

    suspend fun erase(organizationId: UUID, identifier: String): ErasureSummary {
        val id = clean(identifier)
        return tx.inTransaction {
            val records = find(organizationId, id)
            for (r in records) when {
                r.pending -> Unit
                keep(r) -> { repo.eraseContact(r.obligationId, r.lastMovement!!.plusYears(RETENTION_YEARS)); holders.forEach { it.erase(r.obligationId, false) } }
                else -> eraseAll(r.obligationId)
            }
            summary(records).plus(own(organizationId, id, true))
        }
    }

    /** Elimina lo que se pidió eliminar y ya cumplió su plazo de conservación. */
    suspend fun eraseDue() {
        val today = EcuadorTime.local(now()).toLocalDate()
        do {
            val page = repo.due(today, PAGE)
            for (id in page) tx.inTransaction { eraseAll(id) }
        } while (page.size == PAGE)
        holders.forEach { tx.inTransaction { it.eraseExpired() } }
    }

    private suspend fun own(organizationId: UUID, identifier: String, execute: Boolean) = holders.map { it.eraseOwn(organizationId, identifier, execute) }
    private fun ErasureSummary.plus(others: List<OwnRecords>) = copy(otherErased = others.sumOf { it.erased }, otherRetained = others.sumOf { it.retained })

    private suspend fun find(organizationId: UUID, identifier: String) = repo.find(organizationId, identifier, holders.flatMap { it.holding(organizationId, identifier) })
        .map { r -> if (!r.pending && holders.any { it.unresolved(r.obligationId) }) PersonalRecord(r.obligationId, true, r.lastMovement) else r }
    private suspend fun eraseAll(id: UUID) { repo.eraseAll(id, now()); holders.forEach { it.erase(id, true) } }

    private fun keep(r: PersonalRecord) = r.lastMovement != null && r.lastMovement.plusYears(RETENTION_YEARS) > EcuadorTime.local(now()).toLocalDate()

    private fun summary(all: List<PersonalRecord>): ErasureSummary {
        val (pending, closed) = all.partition { it.pending }
        val (retained, erased) = closed.partition(::keep)
        return ErasureSummary(erased.size, retained.size, pending.size, retained.maxOfOrNull { it.lastMovement!!.plusYears(RETENTION_YEARS) })
    }

    private fun clean(v: String): String = v.trim().also { if (it.length !in 3..250) throw InvalidInputException("identifier must be an email or an ID number") }

    private companion object {
        const val RETENTION_YEARS = 7L
        const val PAGE = 100
    }
}
