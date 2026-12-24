package org.stuvvion.stuvpayments.disbursements.application

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.OwnRecords
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.CsvTable
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

enum class BatchStatus { DRAFT, APPROVED, PAID, CANCELLED }
enum class ItemStatus { PENDING, PAID, REJECTED }
enum class AccountType { AHORROS, CORRIENTE }

data class Batch(
    val id: UUID, val organizationId: UUID, val name: String, val status: BatchStatus, val count: Int, val totalCents: Long, val createdBy: String, val createdAt: Instant,
    val approvedBy: String?, val approvedAt: Instant?, val exportedAt: Instant? = null,
)

/** [document] y [account] en claro solo dentro de la aplicación. [detail]: comprobante del banco o motivo del rechazo. */
data class Item(
    val line: Int, val name: String, val document: String, val bank: String, val accountType: AccountType, val account: String, val amountCents: Long, val concept: String,
    val status: ItemStatus, val detail: String?,
)

/** [paid]: la línea se pagó, así que respalda un egreso. [toPay]: está en una orden que todavía se puede pagar. */
class StoredDocument(val batchId: UUID, val line: Int, val document: String, val paid: Boolean, val toPay: Boolean, val createdAt: Instant)

interface DisbursementRepository {
    suspend fun insert(batch: Batch, items: List<Item>)
    suspend fun batches(organizationId: UUID, limit: Int): List<Batch>
    suspend fun batch(organizationId: UUID, id: UUID): Batch?
    suspend fun items(organizationId: UUID, batchId: UUID): List<Item>
    /** Cambia el estado solo si sigue siendo [from]. */
    suspend fun move(id: UUID, from: BatchStatus, to: BatchStatus, by: String, at: Instant): Boolean
    suspend fun markPaid(batchId: UUID, reference: String)
    /** Todas las líneas de la organización con la fecha de la orden: para atender la eliminación de datos. */
    suspend fun documents(organizationId: UUID): List<StoredDocument>
    suspend fun erase(organizationId: UUID, batchId: UUID, line: Int)
    /** Anota la primera descarga. false si ya se había descargado. */
    suspend fun markExported(id: UUID, at: Instant): Boolean
    /** Líneas sin eliminar de órdenes creadas antes de [before]: (organización, orden, línea). */
    suspend fun expired(before: Instant, limit: Int): List<Triple<UUID, UUID, Int>>
    suspend fun selfApproval(organizationId: UUID): Boolean
    suspend fun saveSelfApproval(organizationId: UUID, allowed: Boolean, by: String, at: Instant)
    /** false si esa línea no está pagada ni pendiente. */
    suspend fun reject(batchId: UUID, line: Int, reason: String): Boolean
}

/**
 * STUV DISBURSE: órdenes de pago a terceros. **Aquí no se mueve dinero**: se preparan, el propietario las aprueba, se descargan para pagarlas
 * en el banco de la organización y se anota el resultado.
 */
class DisbursementService(private val repo: DisbursementRepository, private val tx: TransactionRunner, private val clock: Clock) : PersonalDataHolder {
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    /** Columnas: nombre, documento, banco, tipo (AHORROS o CORRIENTE), cuenta, valor y concepto. Un error en una línea rechaza todo el archivo. */
    suspend fun create(organizationId: UUID, name: String, csv: String, by: String): Batch {
        val (separator, rows) = CsvTable.parse(csv, COLUMNS, emptyList(), MAX_ROWS)
        val items = rows.map { row ->
            fun bad(what: String): Nothing = throw InvalidInputException("line ${row.line}: $what")
            fun field(column: String, max: Int) = row[column].also { if (it.isEmpty() || it.length > max || it.any { c -> c.isISOControl() }) bad("$column must have 1-$max characters") }
            val type = AccountType.entries.find { it.name == row["tipo"].uppercase() } ?: bad("tipo must be AHORROS or CORRIENTE")
            val account = field("cuenta", 30)
            if (!ACCOUNT.matches(account)) bad("cuenta must have only digits, letters or dashes")
            val cents = CsvTable.cents(row["valor"], separator)?.takeIf { it in 1..MAX_CENTS } ?: bad("invalid valor")
            Item(row.line, field("nombre", 100), field("documento", 20), field("banco", 60), type, account, cents, field("concepto", 100), ItemStatus.PENDING, null)
        }
        val batch = Batch(
            UUID.randomUUID(), organizationId, text(name, "name", 100), BatchStatus.DRAFT, items.size, items.sumOf { it.amountCents }, by, now(), null, null,
        )
        tx.inTransaction { repo.insert(batch, items) }
        return batch
    }

    suspend fun list(organizationId: UUID): List<Batch> = repo.batches(organizationId, 100)

    suspend fun detail(organizationId: UUID, id: UUID): Pair<Batch, List<Item>> = found(organizationId, id) to repo.items(organizationId, id)

    /** La aprueba una persona distinta de la que la preparó, salvo que la organización permita lo contrario. */
    suspend fun approve(organizationId: UUID, id: UUID, by: String): Batch {
        if (found(organizationId, id).createdBy == by && !repo.selfApproval(organizationId)) throw ConflictException("another person must approve the batch")
        return move(organizationId, id, BatchStatus.DRAFT, BatchStatus.APPROVED, by)
    }

    suspend fun selfApproval(organizationId: UUID): Boolean = repo.selfApproval(organizationId)

    suspend fun allowSelfApproval(organizationId: UUID, allowed: Boolean, by: String) = repo.saveSelfApproval(organizationId, allowed, by, now())

    suspend fun cancel(organizationId: UUID, id: UUID, by: String): Batch {
        val batch = found(organizationId, id)
        if (batch.status != BatchStatus.DRAFT && batch.status != BatchStatus.APPROVED) throw ConflictException("the batch can no longer be cancelled")
        return move(organizationId, id, batch.status, BatchStatus.CANCELLED, by)
    }

    /** Líneas por pagar de una orden aprobada. Si ya se descargó, hay que pedirlo con [again]: cargarla dos veces en el banco paga dos veces. */
    suspend fun export(organizationId: UUID, id: UUID, again: Boolean): List<Item> {
        val batch = found(organizationId, id)
        if (batch.status != BatchStatus.APPROVED) throw ConflictException("only an approved batch can be downloaded")
        if (!repo.markExported(id, now()) && !again) throw ConflictException("the batch was already downloaded")
        return repo.items(organizationId, id).filter { it.status == ItemStatus.PENDING }
    }

    /** El propietario confirma que pagó en su banco las líneas que no rechazó. */
    suspend fun paid(organizationId: UUID, id: UUID, reference: String, by: String): Batch {
        val clean = text(reference, "reference", 60)
        return tx.inTransaction {
            move(organizationId, id, BatchStatus.APPROVED, BatchStatus.PAID, by).also { repo.markPaid(id, clean) }
        }
    }

    suspend fun reject(organizationId: UUID, id: UUID, line: Int, reason: String) {
        val batch = found(organizationId, id)
        if (batch.status != BatchStatus.APPROVED && batch.status != BatchStatus.PAID) throw ConflictException("the batch was not approved")
        if (!repo.reject(id, line, text(reason, "reason", 200))) throw NotFoundException("line")
    }

    override suspend fun erase(obligationId: UUID, complete: Boolean) = Unit

    /** Lo pagado en los últimos siete años se conserva, como lo que respalda un cobro, y lo que está por pagar hasta que se pague o se cancele; el resto se elimina. */
    override suspend fun eraseOwn(organizationId: UUID, identifier: String, execute: Boolean): OwnRecords {
        val limit = retentionLimit()
        val (retained, erasable) = repo.documents(organizationId).filter { it.document.equals(identifier, ignoreCase = true) }.partition { it.toPay || it.paid && it.createdAt > limit }
        if (execute) erasable.forEach { repo.erase(organizationId, it.batchId, it.line) }
        return OwnRecords(erasable.size, retained.size)
    }

    override suspend fun eraseExpired() {
        do {
            val page = repo.expired(retentionLimit(), PAGE)
            for ((organizationId, batchId, line) in page) repo.erase(organizationId, batchId, line)
        } while (page.size == PAGE)
    }

    private fun retentionLimit(): Instant = now().atZone(ZoneOffset.UTC).minusYears(RETENTION_YEARS).toInstant()

    private suspend fun move(organizationId: UUID, id: UUID, from: BatchStatus, to: BatchStatus, by: String): Batch {
        found(organizationId, id)
        if (!repo.move(id, from, to, by, now())) throw ConflictException("the batch is not ${from.name.lowercase()}")
        return found(organizationId, id)
    }

    private suspend fun found(organizationId: UUID, id: UUID) = repo.batch(organizationId, id) ?: throw NotFoundException("batch")

    private fun text(v: String, field: String, max: Int): String = v.trim().also {
        if (it.isEmpty() || it.length > max || it.any { c -> c.isISOControl() }) throw InvalidInputException("$field must have 1-$max characters")
    }

    companion object {
        val COLUMNS = listOf("nombre", "documento", "banco", "tipo", "cuenta", "valor", "concepto")
        const val MAX_ROWS = 1_000
        private const val RETENTION_YEARS = 7L
        private const val PAGE = 200
        private const val MAX_CENTS = 100_000_000L
        private val ACCOUNT = Regex("^[A-Za-z0-9-]{3,30}$")
    }
}
