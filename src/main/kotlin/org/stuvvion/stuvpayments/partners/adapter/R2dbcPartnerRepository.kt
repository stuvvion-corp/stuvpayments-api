package org.stuvvion.stuvpayments.partners.adapter

import io.r2dbc.spi.Readable
import java.nio.ByteBuffer
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.partners.application.Link
import org.stuvvion.stuvpayments.partners.application.PartnerBrand
import org.stuvvion.stuvpayments.partners.application.PartnerRepository
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcPartnerRepository(private val db: DatabaseClient) : PartnerRepository {
    override suspend fun brand(partnerId: UUID): PartnerBrand? =
        db.sql("SELECT org_id, name, color, support, logo IS NOT NULL AS has_logo FROM partner_brand WHERE org_id = :org").bind("org", partnerId)
            .map { r, _ -> PartnerBrand(r.uuid("org_id"), r.text("name"), r.text("color"), r.text("support"), r.bool("has_logo")) }.awaitOneOrNull()

    override suspend fun saveBrand(partnerId: UUID, name: String, color: String, support: String, at: Instant) {
        db.sql(
            """INSERT INTO partner_brand (org_id, name, color, support, updated_at) VALUES (:org, :name, :color, :support, :at)
               ON CONFLICT (org_id) DO UPDATE SET name = excluded.name, color = excluded.color, support = excluded.support, updated_at = excluded.updated_at""",
        ).bind("org", partnerId).bind("name", name).bind("color", color).bind("support", support).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun saveLogo(partnerId: UUID, png: ByteArray?, at: Instant): Boolean =
        db.sql("UPDATE partner_brand SET logo = :logo, updated_at = :at WHERE org_id = :org")
            .bindOrNull("logo", png?.let(ByteBuffer::wrap)).bind("at", at.utc()).bind("org", partnerId).fetch().awaitRowsUpdated() == 1L

    override suspend fun logo(partnerId: UUID): ByteArray? =
        db.sql("SELECT logo FROM partner_brand WHERE org_id = :org AND logo IS NOT NULL").bind("org", partnerId)
            .map { r, _ -> r.get("logo", ByteArray::class.java)!! }.awaitOneOrNull()

    override suspend fun addInvite(codeHash: String, partnerId: UUID, label: String, at: Instant, expiresAt: Instant) {
        db.sql("INSERT INTO partner_invite (code_hash, partner_org, label, created_at, expires_at) VALUES (:hash, :org, :label, :at, :expires)")
            .bind("hash", codeHash).bind("org", partnerId).bind("label", label).bind("at", at.utc()).bind("expires", expiresAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun useInvite(codeHash: String, at: Instant): Pair<UUID, String>? =
        db.sql("UPDATE partner_invite SET used_at = :at WHERE code_hash = :hash AND used_at IS NULL AND expires_at > :at RETURNING partner_org, label")
            .bind("at", at.utc()).bind("hash", codeHash).map { r, _ -> r.uuid("partner_org") to r.text("label") }.awaitOneOrNull()

    override suspend fun linkOf(merchantId: UUID): Link? =
        db.sql("SELECT * FROM partner_merchant WHERE merchant_org = :org AND ended_at IS NULL").bind("org", merchantId).map { r, _ -> r.link() }.awaitOneOrNull()

    override suspend fun link(link: Link): Boolean =
        db.sql("INSERT INTO partner_merchant (merchant_org, partner_org, label, linked_at) VALUES (:merchant, :partner, :label, :at) ON CONFLICT DO NOTHING")
            .bind("merchant", link.merchantId).bind("partner", link.partnerId).bind("label", link.label).bind("at", link.linkedAt.utc()).fetch().awaitRowsUpdated() == 1L

    override suspend fun unlink(merchantId: UUID, at: Instant) {
        db.sql("UPDATE partner_merchant SET ended_at = :at WHERE merchant_org = :org AND ended_at IS NULL").bind("at", at.utc()).bind("org", merchantId).fetch().awaitRowsUpdated()
    }

    override suspend fun saveCommission(merchantId: UUID, bps: Int) {
        db.sql("UPDATE partner_merchant SET commission_bps = :bps WHERE merchant_org = :org AND ended_at IS NULL").bind("bps", bps).bind("org", merchantId).fetch().awaitRowsUpdated()
    }

    override suspend fun merchants(partnerId: UUID): List<Link> =
        db.sql("SELECT * FROM partner_merchant WHERE partner_org = :org AND ended_at IS NULL ORDER BY label").bind("org", partnerId).map { r, _ -> r.link() }.flow().toList()

    private fun Readable.link() = Link(uuid("merchant_org"), uuid("partner_org"), text("label"), instant("linked_at"), get("commission_bps", Int::class.javaObjectType)!!)
}
