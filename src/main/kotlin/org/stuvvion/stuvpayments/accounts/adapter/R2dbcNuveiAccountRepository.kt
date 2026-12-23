package org.stuvvion.stuvpayments.accounts.adapter

import java.util.UUID
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOne
import org.springframework.r2dbc.core.awaitOneOrNull
import io.r2dbc.spi.Readable
import org.stuvvion.stuvpayments.accounts.application.NuveiAccountRepository
import org.stuvvion.stuvpayments.accounts.domain.NuveiAccount
import org.stuvvion.stuvpayments.accounts.domain.NuveiEnvironment
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcNuveiAccountRepository(private val db: DatabaseClient) : NuveiAccountRepository {
    override suspend fun find(organizationId: UUID): NuveiAccount? =
        db.sql("SELECT * FROM nuvei_account WHERE org_id = :org").bind("org", organizationId).map { r, _ -> r.account() }.awaitOneOrNull()

    override suspend fun findById(id: UUID): NuveiAccount? =
        db.sql("SELECT * FROM nuvei_account WHERE id = :id").bind("id", id).map { r, _ -> r.account() }.awaitOneOrNull()

    override suspend fun save(account: NuveiAccount): NuveiAccount = db.sql(
        """INSERT INTO nuvei_account (id, org_id, display_name, environment, app_code, app_key_cipher, enabled, updated_at)
           VALUES (:id, :org, :name, :env, :code, :key, :enabled, :at)
           ON CONFLICT (org_id) DO UPDATE SET display_name = excluded.display_name, environment = excluded.environment, app_code = excluded.app_code,
             app_key_cipher = excluded.app_key_cipher, enabled = excluded.enabled, updated_at = excluded.updated_at
           RETURNING *""",
    ).bind("id", account.id).bind("org", account.organizationId).bind("name", account.displayName).bind("env", account.environment.name).bind("code", account.appCode)
        .bind("key", account.appKeyCipher).bind("enabled", account.enabled).bind("at", account.updatedAt.utc()).map { r, _ -> r.account() }.awaitOne()

    private fun Readable.account() = NuveiAccount(
        uuid("id"), uuid("org_id"), text("display_name"), NuveiEnvironment.valueOf(text("environment")), text("app_code"), text("app_key_cipher"), bool("enabled"), instant("updated_at"),
    )
}
