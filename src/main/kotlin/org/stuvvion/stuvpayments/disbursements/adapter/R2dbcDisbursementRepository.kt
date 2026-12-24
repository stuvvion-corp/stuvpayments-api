package org.stuvvion.stuvpayments.disbursements.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.disbursements.application.AccountType
import org.stuvvion.stuvpayments.disbursements.application.Batch
import org.stuvvion.stuvpayments.disbursements.application.BatchStatus
import org.stuvvion.stuvpayments.disbursements.application.DisbursementRepository
import org.stuvvion.stuvpayments.disbursements.application.Item
import org.stuvvion.stuvpayments.disbursements.application.ItemStatus
import org.stuvvion.stuvpayments.disbursements.application.StoredDocument
import org.stuvvion.stuvpayments.shared.adapter.*
import org.stuvvion.stuvpayments.shared.application.SecretCipher

class R2dbcDisbursementRepository(private val db: DatabaseClient, private val cipher: SecretCipher) : DisbursementRepository {
    private val ERASED = "Datos eliminados"
    private fun context(organizationId: UUID, batchId: UUID, line: Int) = "disbursement:$organizationId:$batchId:$line"

    override suspend fun insert(batch: Batch, items: List<Item>) {
        db.sql(
            """INSERT INTO disbursement_batch (id, org_id, name, status, item_count, total_cents, created_by, created_at, updated_by, updated_at)
               VALUES (:id, :org, :name, :status, :count, :total, :by, :at, :by, :at)""",
        ).bind("id", batch.id).bind("org", batch.organizationId).bind("name", batch.name).bind("status", batch.status.name).bind("count", batch.count).bind("total", batch.totalCents)
            .bind("by", batch.createdBy).bind("at", batch.createdAt.utc()).fetch().awaitRowsUpdated()
        for (i in items) {
            val context = context(batch.organizationId, batch.id, i.line)
            db.sql(
                """INSERT INTO disbursement_item (batch_id, line, org_id, name, document, bank, account_type, account, amount_cents, concept, status)
                   VALUES (:batch, :line, :org, :name, :document, :bank, :type, :account, :amount, :concept, :status)""",
            ).bind("batch", batch.id).bind("line", i.line).bind("org", batch.organizationId).bind("name", i.name).bind("document", cipher.encrypt(i.document, context))
                .bind("bank", i.bank).bind("type", i.accountType.name).bind("account", cipher.encrypt(i.account, context)).bind("amount", i.amountCents).bind("concept", i.concept)
                .bind("status", i.status.name).fetch().awaitRowsUpdated()
        }
    }

    override suspend fun batches(organizationId: UUID, limit: Int): List<Batch> =
        db.sql("SELECT * FROM disbursement_batch WHERE org_id = :org ORDER BY created_at DESC LIMIT :limit").bind("org", organizationId).bind("limit", limit)
            .map { r, _ -> r.batch() }.flow().toList()

    override suspend fun batch(organizationId: UUID, id: UUID): Batch? =
        db.sql("SELECT * FROM disbursement_batch WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.batch() }.awaitOneOrNull()

    override suspend fun items(organizationId: UUID, batchId: UUID): List<Item> =
        db.sql("SELECT * FROM disbursement_item WHERE org_id = :org AND batch_id = :id ORDER BY line").bind("org", organizationId).bind("id", batchId).map { r, _ ->
            val line = r.get("line", Int::class.javaObjectType)!!
            val context = context(organizationId, batchId, line)
            Item(
                line, r.text("name"), cipher.decrypt(r.text("document"), context), r.text("bank"), AccountType.valueOf(r.text("account_type")), cipher.decrypt(r.text("account"), context),
                r.long("amount_cents"), r.text("concept"), ItemStatus.valueOf(r.text("status")), r.textOrNull("detail"),
            )
        }.flow().toList()

    override suspend fun move(id: UUID, from: BatchStatus, to: BatchStatus, by: String, at: Instant): Boolean {
        val approval = if (to == BatchStatus.APPROVED) ", approved_by = :by, approved_at = :at" else ""
        return db.sql("UPDATE disbursement_batch SET status = :to, updated_by = :by, updated_at = :at$approval WHERE id = :id AND status = :from")
            .bind("to", to.name).bind("by", by).bind("at", at.utc()).bind("id", id).bind("from", from.name).fetch().awaitRowsUpdated() == 1L
    }

    override suspend fun markPaid(batchId: UUID, reference: String) {
        db.sql("UPDATE disbursement_item SET status = 'PAID', detail = :reference WHERE batch_id = :id AND status = 'PENDING'")
            .bind("reference", reference).bind("id", batchId).fetch().awaitRowsUpdated()
    }

    override suspend fun documents(organizationId: UUID): List<StoredDocument> =
        db.sql("SELECT i.batch_id, i.line, i.document, i.status, b.status AS batch_status, b.created_at FROM disbursement_item i JOIN disbursement_batch b ON b.id = i.batch_id WHERE i.org_id = :org AND i.name <> '$ERASED'")
            .bind("org", organizationId).map { r, _ ->
                val batch = r.uuid("batch_id")
                val line = r.get("line", Int::class.javaObjectType)!!
                StoredDocument(batch, line, cipher.decrypt(r.text("document"), context(organizationId, batch, line)), r.text("status") == "PAID",
                    r.text("status") == "PENDING" && r.text("batch_status") in listOf("DRAFT", "APPROVED"), r.instant("created_at"))
            }.flow().toList()

    override suspend fun erase(organizationId: UUID, batchId: UUID, line: Int) {
        val context = context(organizationId, batchId, line)
        db.sql("UPDATE disbursement_item SET name = '$ERASED', document = :empty, account = :empty, concept = '$ERASED', detail = NULL WHERE batch_id = :id AND line = :line")
            .bind("empty", cipher.encrypt("", context)).bind("id", batchId).bind("line", line).fetch().awaitRowsUpdated()
    }

    override suspend fun markExported(id: UUID, at: Instant): Boolean =
        db.sql("UPDATE disbursement_batch SET exported_at = :at WHERE id = :id AND exported_at IS NULL").bind("at", at.utc()).bind("id", id).fetch().awaitRowsUpdated() == 1L

    override suspend fun expired(before: Instant, limit: Int): List<Triple<UUID, UUID, Int>> =
        db.sql("SELECT i.org_id, i.batch_id, i.line FROM disbursement_item i JOIN disbursement_batch b ON b.id = i.batch_id WHERE b.created_at < :before AND i.name <> '$ERASED' LIMIT :limit")
            .bind("before", before.utc()).bind("limit", limit).map { r, _ -> Triple(r.uuid("org_id"), r.uuid("batch_id"), r.get("line", Int::class.javaObjectType)!!) }.flow().toList()

    override suspend fun selfApproval(organizationId: UUID): Boolean =
        db.sql("SELECT self_approval FROM disbursement_settings WHERE org_id = :org").bind("org", organizationId)
            .map { r, _ -> r.get("self_approval", Boolean::class.javaObjectType)!! }.awaitOneOrNull() ?: false

    override suspend fun saveSelfApproval(organizationId: UUID, allowed: Boolean, by: String, at: Instant) {
        db.sql(
            """INSERT INTO disbursement_settings (org_id, self_approval, updated_by, updated_at) VALUES (:org, :allowed, :by, :at)
               ON CONFLICT (org_id) DO UPDATE SET self_approval = :allowed, updated_by = :by, updated_at = :at""",
        ).bind("org", organizationId).bind("allowed", allowed).bind("by", by).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun reject(batchId: UUID, line: Int, reason: String): Boolean =
        db.sql("UPDATE disbursement_item SET status = 'REJECTED', detail = :reason WHERE batch_id = :id AND line = :line AND status <> 'REJECTED'")
            .bind("reason", reason).bind("id", batchId).bind("line", line).fetch().awaitRowsUpdated() == 1L

    private fun Readable.batch() = Batch(
        uuid("id"), uuid("org_id"), text("name"), BatchStatus.valueOf(text("status")), get("item_count", Int::class.javaObjectType)!!, long("total_cents"), text("created_by"),
        instant("created_at"), textOrNull("approved_by"), instantOrNull("approved_at"), instantOrNull("exported_at"),
    )
}
