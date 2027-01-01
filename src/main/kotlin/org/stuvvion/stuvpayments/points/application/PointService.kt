package org.stuvvion.stuvpayments.points.application

import java.math.BigDecimal
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import org.stuvvion.stuvpayments.accounts.api.GatewayAccountsApi
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.collections.api.NewCharge
import org.stuvvion.stuvpayments.collections.api.ObligationsApi
import org.stuvvion.stuvpayments.collections.api.OpenedCharge
import org.stuvvion.stuvpayments.points.domain.CollectionPoint
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

interface PointRepository {
    /** false si ya hay un punto con ese código. */
    suspend fun insert(point: CollectionPoint): Boolean
    suspend fun update(point: CollectionPoint)
    suspend fun all(organizationId: UUID): List<CollectionPoint>
    suspend fun byId(organizationId: UUID, id: UUID): CollectionPoint?
    suspend fun byToken(token: String): CollectionPoint?
    /** No hace nada si ese cobro ya estaba anotado. */
    suspend fun addCharge(pointId: UUID, organizationId: UUID, obligationId: UUID, at: Instant)
    suspend fun chargesSince(pointId: UUID, since: Instant): Long
    /** Cobros sin cerrar creados antes de [before]: (organización, cobro). */
    suspend fun openBefore(before: Instant, limit: Int): List<Pair<UUID, UUID>>
    suspend fun close(obligationId: UUID, at: Instant)
}

/** Lo que se puede cambiar de un punto. El código no cambia: ya está en las referencias. */
data class PointData(val name: String, val branch: String, val register: String, val concept: String, val amountCents: Long?, val vatPercent: BigDecimal, val active: Boolean)

/** [enabled]: la organización puede cobrar con tarjeta. */
class PointView(val point: CollectionPoint, val merchant: String, val privacyUrl: String, val requiresBuyer: Boolean, val enabled: Boolean)

/** [nonce] identifica un formulario: enviarlo dos veces crea un solo cobro. [amountCents] se ignora si el punto tiene valor fijo. */
data class ScanInput(val nonce: String, val payerName: String, val payerEmail: String, val concept: String, val amountCents: Long?, val buyer: Buyer?)

/**
 * QR fijo por local o caja. Quien lo escanea llena sus datos y queda un cobro normal, que se paga, factura y liquida como los demás.
 * No es un QR interbancario: abre la página de pago de la organización.
 */
class PointService(
    private val repo: PointRepository, private val charges: ObligationsApi, private val accounts: GatewayAccountsApi, private val clock: Clock, publicUrl: String,
) {
    private val base = publicUrl.trimEnd('/')
    private val random = SecureRandom()
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    fun url(point: CollectionPoint) = "$base/q/${point.publicToken}"

    fun nonce(): String = token(18)

    suspend fun create(organizationId: UUID, code: String, data: PointData): CollectionPoint {
        val cleanCode = code.trim().uppercase()
        if (!CODE.matches(cleanCode)) throw InvalidInputException("code must have 2-20 letters, digits or dashes")
        val d = validated(data)
        val now = now()
        val point = CollectionPoint(UUID.randomUUID(), organizationId, cleanCode, d.name, d.branch, d.register, token(24), d.concept, d.amountCents, d.vatPercent, d.active, now, now)
        if (!repo.insert(point)) throw ConflictException("code already exists")
        return point
    }

    suspend fun update(organizationId: UUID, id: UUID, data: PointData): CollectionPoint {
        val old = repo.byId(organizationId, id) ?: throw NotFoundException("collection point")
        val d = validated(data)
        val point = old.copy(name = d.name, branch = d.branch, register = d.register, concept = d.concept, amountCents = d.amountCents, vatPercent = d.vatPercent, active = d.active, updatedAt = now())
        repo.update(point)
        return point
    }

    suspend fun list(organizationId: UUID): List<CollectionPoint> = repo.all(organizationId)

    /** Un punto desactivado responde igual que uno que no existe. */
    suspend fun view(token: String): PointView {
        val p = repo.byToken(token)?.takeIf { it.active } ?: throw NotFoundException("collection point")
        return PointView(p, accounts.displayName(p.organizationId).orEmpty(), charges.privacyUrl(p.organizationId), charges.requiresBuyer(p.organizationId), accounts.active(p.organizationId) != null)
    }

    suspend fun scan(token: String, input: ScanInput): OpenedCharge {
        val view = view(token)
        val p = view.point
        if (!view.enabled) throw ConflictException("card payments are not enabled")
        if (!NONCE.matches(input.nonce)) throw InvalidInputException("nonce")
        val amount = p.amountCents ?: input.amountCents ?: throw InvalidInputException("amount")
        val now = now()
        // Cada envío crea un cobro sin sesión: el tope evita que un abuso llene la cuenta de la organización.
        if (repo.chargesSince(p.id, now.minus(Duration.ofHours(1))) >= MAX_PER_HOUR) throw ConflictException("too many charges in the last hour")
        val suffix = MessageDigest.getInstance("SHA-256").digest("${p.id}:${input.nonce}".toByteArray()).take(5).joinToString("") { "%02X".format(it) }
        val opened = charges.openCharge(
            p.organizationId, "qr-${p.id}-${input.nonce}",
            NewCharge("${p.code}-$suffix", input.payerName, input.payerEmail, input.concept.ifBlank { p.concept }, amount, p.vatPercent, input.buyer),
        )
        repo.addCharge(p.id, p.organizationId, opened.id, now)
        return opened
    }

    /** Anula los cobros de QR que nadie pagó en [UNPAID_LIFETIME]. */
    suspend fun closeUnpaid() {
        for ((organizationId, obligationId) in repo.openBefore(now().minus(UNPAID_LIFETIME), BATCH)) {
            charges.cancelUnpaid(organizationId, obligationId)
            repo.close(obligationId, now())
        }
    }

    private fun token(bytes: Int) = ByteArray(bytes).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private fun validated(d: PointData): PointData {
        if (d.amountCents != null && d.amountCents !in 1..MAX_CENTS) throw InvalidInputException("amountCents must be between 1 and $MAX_CENTS")
        if (d.vatPercent < BigDecimal.ZERO || d.vatPercent >= BigDecimal(100) || d.vatPercent.stripTrailingZeros().scale() > 2) throw InvalidInputException("vatPercent is not valid")
        return d.copy(
            name = text(d.name, "name", 100), branch = text(d.branch, "branch", 100, optional = true), register = text(d.register, "register", 100, optional = true),
            concept = text(d.concept, "concept", 200), vatPercent = d.vatPercent.setScale(2),
        )
    }

    private fun text(v: String, field: String, max: Int, optional: Boolean = false): String {
        val t = v.trim()
        if ((t.isEmpty() && !optional) || t.length > max || t.any { it.isISOControl() }) throw InvalidInputException("$field must have 1-$max characters")
        return t
    }

    companion object {
        val UNPAID_LIFETIME: Duration = Duration.ofHours(24)
        const val MAX_PER_HOUR = 120L
        private const val BATCH = 200
        private const val MAX_CENTS = 100_000_000L
        private val CODE = Regex("^[A-Z0-9][A-Z0-9-]{1,19}$")
        private val NONCE = Regex("^[A-Za-z0-9_-]{16,40}$")
    }
}
