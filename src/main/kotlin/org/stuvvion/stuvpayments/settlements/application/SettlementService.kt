package org.stuvvion.stuvpayments.settlements.application

import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.SettlementApi
import org.stuvvion.stuvpayments.collections.api.SettlementResult
import org.stuvvion.stuvpayments.settlements.domain.SettlementFile
import org.stuvvion.stuvpayments.settlements.domain.SettlementRow
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException

interface SettlementRepository {
    /** false si la organización ya importó ese archivo. */
    suspend fun insertImport(id: UUID, organizationId: UUID, fileHash: String, by: String, at: Instant): Boolean
    suspend fun insertRow(importId: UUID, row: SettlementRow, result: SettlementResult)
}

class SettledRow(val row: SettlementRow, val result: SettlementResult)
class ImportReport(val id: UUID, val rows: List<SettledRow>)

class SettlementService(private val repo: SettlementRepository, private val payments: SettlementApi, private val tx: TransactionRunner, private val clock: Clock) {

    /** Todo el archivo o nada. */
    suspend fun import(organizationId: UUID, by: String, text: String): ImportReport {
        val rows = SettlementFile.parse(text)
        val hash = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val id = UUID.randomUUID()
        return tx.inTransaction {
            if (!repo.insertImport(id, organizationId, hash, by, now)) throw ConflictException("this file was already imported")
            // Siempre en el mismo orden, para que dos importaciones simultáneas no se bloqueen entre sí.
            val done = rows.sortedBy { it.providerTx }.map { r ->
                SettledRow(r, payments.settle(organizationId, r.providerTx, r.grossCents, r.netCents, now)).also { repo.insertRow(id, r, it.result) }
            }
            ImportReport(id, done.sortedBy { it.row.number })
        }
    }
}
