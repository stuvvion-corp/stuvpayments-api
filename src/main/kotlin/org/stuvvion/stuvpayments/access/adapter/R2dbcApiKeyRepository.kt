package org.stuvvion.stuvpayments.access.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.access.application.ApiKeyRepository
import org.stuvvion.stuvpayments.access.domain.ApiKey
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcApiKeyRepository(private val db: DatabaseClient) : ApiKeyRepository {
    override suspend fun insert(key: ApiKey, hash: String) {
        db.sql("INSERT INTO api_key (id, org_id, name, prefix, key_hash, created_by, created_at, can_record_payments) VALUES (:id, :org, :name, :prefix, :hash, :by, :at, :payments)")
            .bind("id", key.id).bind("org", key.organizationId).bind("name", key.name).bind("prefix", key.prefix).bind("hash", hash).bind("by", key.createdBy)
            .bind("at", key.createdAt.utc()).bind("payments", key.canRecordPayments).fetch().awaitRowsUpdated()
    }

    override suspend fun active(hash: String): ApiKey? =
        db.sql("SELECT * FROM api_key WHERE key_hash = :hash AND revoked_at IS NULL").bind("hash", hash).map { r, _ -> r.key() }.awaitOneOrNull()

    override suspend fun all(organizationId: UUID): List<ApiKey> =
        db.sql("SELECT * FROM api_key WHERE org_id = :org ORDER BY created_at DESC").bind("org", organizationId).map { r, _ -> r.key() }.flow().toList()

    override suspend fun revoke(organizationId: UUID, id: UUID, at: Instant): Boolean =
        db.sql("UPDATE api_key SET revoked_at = :at WHERE org_id = :org AND id = :id AND revoked_at IS NULL").bind("at", at.utc()).bind("org", organizationId).bind("id", id)
            .fetch().awaitRowsUpdated() == 1L

    private fun Readable.key() = ApiKey(uuid("id"), uuid("org_id"), text("name"), text("prefix"), text("created_by"), instant("created_at"), instantOrNull("revoked_at"), bool("can_record_payments"))
}
