package org.stuvvion.stuvpayments.accounts.adapter

import io.r2dbc.spi.Readable
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOne
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.accounts.application.GatewayAccountRepository
import org.stuvvion.stuvpayments.accounts.domain.GatewayAccount
import org.stuvvion.stuvpayments.accounts.domain.GatewayEnvironment
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcGatewayAccountRepository(private val db: DatabaseClient) : GatewayAccountRepository {
    override suspend fun list(organizationId: UUID): List<GatewayAccount> =
        db.sql("SELECT * FROM nuvei_account WHERE org_id = :org ORDER BY provider").bind("org", organizationId).map { r, _ -> r.account() }.flow().toList()

    override suspend fun findById(id: UUID): GatewayAccount? =
        db.sql("SELECT * FROM nuvei_account WHERE id = :id").bind("id", id).map { r, _ -> r.account() }.awaitOneOrNull()

    override suspend fun save(account: GatewayAccount): GatewayAccount {
        if (account.enabled) {
            db.sql("UPDATE nuvei_account SET enabled = false WHERE org_id = :org AND provider <> :provider AND enabled")
                .bind("org", account.organizationId).bind("provider", account.provider).fetch().awaitRowsUpdated()
        }
        return db.sql(
            """INSERT INTO nuvei_account (id, org_id, provider, display_name, environment, app_code, app_key_cipher, extra_cipher, enabled, updated_at)
               VALUES (:id, :org, :provider, :name, :env, :code, :key, :extra, :enabled, :at)
               ON CONFLICT (org_id, provider) DO UPDATE SET display_name = excluded.display_name, environment = excluded.environment, app_code = excluded.app_code,
                 app_key_cipher = excluded.app_key_cipher, extra_cipher = excluded.extra_cipher, enabled = excluded.enabled, updated_at = excluded.updated_at
               RETURNING *""",
        ).bind("id", account.id).bind("org", account.organizationId).bind("provider", account.provider).bind("name", account.displayName).bind("env", account.environment.name)
            .bind("code", account.publicKey).bind("key", account.secretCipher).bindOrNull("extra", account.extraCipher).bind("enabled", account.enabled)
            .bind("at", account.updatedAt.utc()).map { r, _ -> r.account() }.awaitOne()
    }

    private fun Readable.account() = GatewayAccount(
        uuid("id"), uuid("org_id"), text("provider"), text("display_name"), GatewayEnvironment.valueOf(text("environment")), text("app_code"), text("app_key_cipher"),
        textOrNull("extra_cipher"), bool("enabled"), instant("updated_at"),
    )
}
