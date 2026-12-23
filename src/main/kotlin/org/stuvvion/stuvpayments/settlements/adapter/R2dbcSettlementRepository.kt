package org.stuvvion.stuvpayments.settlements.adapter

import java.time.Instant
import java.util.UUID
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.stuvvion.stuvpayments.collections.api.SettlementResult
import org.stuvvion.stuvpayments.settlements.application.SettlementRepository
import org.stuvvion.stuvpayments.settlements.domain.SettlementRow
import org.stuvvion.stuvpayments.shared.adapter.utc

class R2dbcSettlementRepository(private val db: DatabaseClient) : SettlementRepository {
    override suspend fun insertImport(id: UUID, organizationId: UUID, fileHash: String, by: String, at: Instant): Boolean =
        db.sql("INSERT INTO settlement_import (id, org_id, file_hash, imported_by, imported_at) VALUES (:id, :org, :hash, :by, :at) ON CONFLICT (org_id, file_hash) DO NOTHING")
            .bind("id", id).bind("org", organizationId).bind("hash", fileHash).bind("by", by).bind("at", at.utc()).fetch().awaitRowsUpdated() == 1L

    override suspend fun insertRow(importId: UUID, row: SettlementRow, result: SettlementResult) {
        db.sql("INSERT INTO settlement_line (import_id, line_no, provider_tx, gross_cents, net_cents, paid_on, result) VALUES (:id, :no, :tx, :gross, :net, :paid, :result)")
            .bind("id", importId).bind("no", row.number).bind("tx", row.providerTx).bind("gross", row.grossCents).bind("net", row.netCents).bind("paid", row.paidOn)
            .bind("result", result.name).fetch().awaitRowsUpdated()
    }
}
