package org.stuvvion.stuvpayments.ledger.application

import java.time.Instant
import java.util.UUID
import org.stuvvion.stuvpayments.ledger.api.AccountBalance
import org.stuvvion.stuvpayments.ledger.api.EntryKind
import org.stuvvion.stuvpayments.ledger.api.LedgerApi
import org.stuvvion.stuvpayments.ledger.api.Posting

interface LedgerRepository {
    suspend fun insert(id: UUID, organizationId: UUID, kind: EntryKind, sourceId: UUID, at: Instant, postings: List<Posting>)
    suspend fun balances(organizationId: UUID): List<AccountBalance>
}

class LedgerService(private val repo: LedgerRepository) : LedgerApi {
    override suspend fun post(organizationId: UUID, kind: EntryKind, sourceId: UUID, at: Instant, postings: List<Posting>) {
        val lines = postings.filter { it.cents != 0L }
        check(lines.size >= 2 && lines.sumOf { it.cents } == 0L) { "unbalanced entry" }
        repo.insert(UUID.randomUUID(), organizationId, kind, sourceId, at, lines)
    }

    suspend fun balances(organizationId: UUID): List<AccountBalance> = repo.balances(organizationId)
}
