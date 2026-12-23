package org.stuvvion.stuvpayments.ledger.adapter

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.ledger.api.AccountBalance
import org.stuvvion.stuvpayments.ledger.api.EntryKind
import org.stuvvion.stuvpayments.ledger.api.LedgerAccount
import org.stuvvion.stuvpayments.ledger.api.Posting
import org.stuvvion.stuvpayments.ledger.application.LedgerRepository
import org.stuvvion.stuvpayments.shared.adapter.long
import org.stuvvion.stuvpayments.shared.adapter.text
import org.stuvvion.stuvpayments.shared.adapter.utc

class R2dbcLedgerRepository(private val db: DatabaseClient) : LedgerRepository {
    override suspend fun insert(id: UUID, organizationId: UUID, kind: EntryKind, sourceId: UUID, at: Instant, postings: List<Posting>) {
        db.sql("INSERT INTO ledger_entry (id, org_id, kind, source_id, occurred_at) VALUES (:id, :org, :kind, :source, :at)")
            .bind("id", id).bind("org", organizationId).bind("kind", kind.name).bind("source", sourceId).bind("at", at.utc()).fetch().awaitRowsUpdated()
        for (p in postings) {
            db.sql("INSERT INTO ledger_line (entry_id, account, debit, credit) VALUES (:id, :account, :debit, :credit)")
                .bind("id", id).bind("account", p.account.name).bind("debit", maxOf(p.cents, 0)).bind("credit", maxOf(-p.cents, 0)).fetch().awaitRowsUpdated()
        }
    }

    override suspend fun balances(organizationId: UUID): List<AccountBalance> = db.sql(
        "SELECT l.account, sum(l.debit)::bigint AS debit, sum(l.credit)::bigint AS credit FROM ledger_line l JOIN ledger_entry e ON e.id = l.entry_id WHERE e.org_id = :org GROUP BY l.account ORDER BY l.account",
    ).bind("org", organizationId).map { r, _ -> AccountBalance(LedgerAccount.valueOf(r.text("account")), r.long("debit"), r.long("credit")) }.flow().toList()
}
