package org.stuvvion.stuvpayments.partners.application

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.ReceivableFilter
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.shared.application.Brand
import org.stuvvion.stuvpayments.shared.application.Brands
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.ForbiddenOperationException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

data class PartnerBrand(val organizationId: UUID, val name: String, val color: String, val support: String, val hasLogo: Boolean)
data class Link(val merchantId: UUID, val partnerId: UUID, val label: String, val linkedAt: Instant, val commissionBps: Int = 0)

interface PartnerRepository {
    suspend fun brand(partnerId: UUID): PartnerBrand?
    suspend fun saveBrand(partnerId: UUID, name: String, color: String, support: String, at: Instant)
    /** false si el socio todavía no guardó su marca. */
    suspend fun saveLogo(partnerId: UUID, png: ByteArray?, at: Instant): Boolean
    suspend fun logo(partnerId: UUID): ByteArray?
    suspend fun addInvite(codeHash: String, partnerId: UUID, label: String, at: Instant, expiresAt: Instant)
    /** Marca el código como usado y devuelve (socio, etiqueta). null si no existe, caducó o ya se usó. */
    suspend fun useInvite(codeHash: String, at: Instant): Pair<UUID, String>?
    suspend fun linkOf(merchantId: UUID): Link?
    /** false si el comercio ya tiene socio. */
    suspend fun link(link: Link): Boolean
    suspend fun unlink(merchantId: UUID, at: Instant)
    suspend fun saveCommission(merchantId: UUID, bps: Int)
    suspend fun merchants(partnerId: UUID): List<Link>
}

/** Totales de un comercio. El socio no ve cobros ni datos de quienes pagan. */
class MerchantTotals(val link: Link, val name: String, val paidCount: Long, val paidCents: Long, val pendingCount: Long, val pendingCents: Long) {
    /** Redondeada al centavo. */
    val commissionCents: Long get() = (paidCents * link.commissionBps + 5_000) / 10_000
}

/**
 * Nivel Plataforma → Socio → Comercio. Quién es socio lo decide quien opera la plataforma ([partners]);
 * un comercio solo pertenece a un socio si su propietario escribe el código que este le dio, y puede salir cuando quiera.
 */
class PartnerService(
    private val repo: PartnerRepository, private val receivables: ReceivablesApi, private val tx: TransactionRunner, private val clock: Clock, private val partners: Set<UUID>,
) : Brands {
    private val random = SecureRandom()
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    fun isPartner(organizationId: UUID) = organizationId in partners

    private fun partner(organizationId: UUID) {
        if (!isPartner(organizationId)) throw ForbiddenOperationException("this organization is not a partner")
    }

    suspend fun brand(organizationId: UUID): PartnerBrand? = repo.brand(organizationId)

    suspend fun saveBrand(organizationId: UUID, name: String, color: String, support: String): PartnerBrand {
        partner(organizationId)
        val cleanColor = color.trim().uppercase()
        if (!COLOR.matches(cleanColor)) throw InvalidInputException("color must be #RRGGBB")
        if (contrastWithWhite(cleanColor) < 4.5) throw InvalidInputException("color is too light for white text")
        repo.saveBrand(organizationId, text(name, "name", 60), cleanColor, support.trim().also { if (it.length > 100 || it.any { c -> c.isISOControl() }) throw InvalidInputException("support must have up to 100 characters") }, now())
        return repo.brand(organizationId)!!
    }

    /** [png] null: quita el logotipo. */
    suspend fun saveLogo(organizationId: UUID, png: ByteArray?) {
        partner(organizationId)
        if (png != null && (png.size > MAX_LOGO || png.size < PNG.size || !png.copyOf(PNG.size).contentEquals(PNG))) throw InvalidInputException("logo must be a PNG of up to 100 KB")
        if (!repo.saveLogo(organizationId, png, now())) throw ConflictException("save the brand first")
    }

    /** Solo de quien sigue siendo socio. */
    suspend fun logo(partnerId: UUID): ByteArray? = if (isPartner(partnerId)) repo.logo(partnerId) else null

    /** El código se muestra una sola vez y vale [INVITE_LIFETIME]. */
    suspend fun invite(organizationId: UUID, label: String): Pair<String, Instant> {
        partner(organizationId)
        val code = ByteArray(12).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val now = now()
        val expires = now.plus(INVITE_LIFETIME)
        repo.addInvite(hash(code), organizationId, text(label, "label", 100), now, expires)
        return code to expires
    }

    suspend fun join(merchantId: UUID, code: String): PartnerBrand? {
        if (isPartner(merchantId)) throw ConflictException("a partner cannot join another partner")
        return tx.inTransaction {
            if (repo.linkOf(merchantId) != null) throw ConflictException("leave your current partner first")
            val now = now()
            val (partnerId, label) = repo.useInvite(hash(code.trim()), now)?.takeIf { isPartner(it.first) } ?: throw NotFoundException("invite")
            if (!repo.link(Link(merchantId, partnerId, label, now))) throw ConflictException("leave your current partner first")
            repo.brand(partnerId)
        }
    }

    /** El socio de un comercio, o null. */
    suspend fun partnerOf(merchantId: UUID): Pair<Link, PartnerBrand?>? = repo.linkOf(merchantId)?.takeIf { isPartner(it.partnerId) }?.let { it to repo.brand(it.partnerId) }

    suspend fun leave(merchantId: UUID) = repo.unlink(merchantId, now())

    suspend fun remove(organizationId: UUID, merchantId: UUID) {
        partner(organizationId)
        if (repo.linkOf(merchantId)?.partnerId != organizationId) throw NotFoundException("merchant")
        repo.unlink(merchantId, now())
    }

    suspend fun setCommission(organizationId: UUID, merchantId: UUID, bps: Int) {
        partner(organizationId)
        if (bps !in 0..MAX_COMMISSION_BPS) throw InvalidInputException("commission must be between 0 and 50 percent")
        if (repo.linkOf(merchantId)?.partnerId != organizationId) throw NotFoundException("merchant")
        repo.saveCommission(merchantId, bps)
    }

    /**
     * Pagado y pendiente hoy, por comercio. Sin [month], lo pagado en los últimos 30 días; con [month], lo pagado ese mes desde que el comercio se unió,
     * que es la base de la comisión.
     */
    suspend fun merchants(organizationId: UUID, month: YearMonth? = null): List<MerchantTotals> {
        partner(organizationId)
        val today = EcuadorTime.local(now()).toLocalDate()
        return repo.merchants(organizationId).map { link ->
            val joined = EcuadorTime.local(link.linkedAt).toLocalDate()
            val from = month?.atDay(1)?.let { maxOf(it, joined) } ?: today.minusDays(29)
            val to = month?.atEndOfMonth() ?: today
            val paid = if (from > to) null else receivables.search(link.merchantId, ReceivableFilter(status = "PAID", paidFrom = from, paidTo = to), 1)
            val pending = receivables.search(link.merchantId, ReceivableFilter(status = "PENDING"), 1)
            MerchantTotals(link, receivables.merchant(link.merchantId), paid?.count ?: 0, paid?.totalCents ?: 0, pending.count, pending.totalCents)
        }
    }

    override suspend fun of(merchantOrganizationId: UUID): Brand? = partnerOf(merchantOrganizationId)?.second?.let {
        Brand(it.name, it.color, it.support, if (it.hasLogo) "/brand/${it.organizationId}.png" else null)
    }

    private fun text(v: String, field: String, max: Int): String = v.trim().also {
        if (it.isEmpty() || it.length > max || it.any { c -> c.isISOControl() }) throw InvalidInputException("$field must have 1-$max characters")
    }

    private fun hash(code: String) = MessageDigest.getInstance("SHA-256").digest(code.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Contraste WCAG entre el color y el blanco. */
    private fun contrastWithWhite(color: String): Double {
        val (r, g, b) = listOf(1, 3, 5).map { color.substring(it, it + 2).toInt(16) / 255.0 }.map { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        return 1.05 / (0.2126 * r + 0.7152 * g + 0.0722 * b + 0.05)
    }

    companion object {
        val INVITE_LIFETIME: Duration = Duration.ofDays(7)
        const val MAX_COMMISSION_BPS = 5_000
        const val MAX_LOGO = 100 * 1024
        private val COLOR = Regex("^#[0-9A-F]{6}$")
        private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    }
}
