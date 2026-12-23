package org.stuvvion.stuvpayments.ai.application

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.stuvvion.stuvpayments.ai.domain.AiCall
import org.stuvvion.stuvpayments.ai.domain.AiOperation
import org.stuvvion.stuvpayments.ai.domain.EntryKind
import org.stuvvion.stuvpayments.ai.domain.TokenEntry
import org.stuvvion.stuvpayments.ai.domain.TokenPackage
import org.stuvvion.stuvpayments.ai.domain.TokenPurchase
import org.stuvvion.stuvpayments.collections.api.ChargeOrder
import org.stuvvion.stuvpayments.collections.api.IssuedCharge
import org.stuvvion.stuvpayments.collections.api.PaidReceivable
import org.stuvvion.stuvpayments.collections.api.ReceivableListener
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.InsufficientTokensException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

class TokenBalance(val available: Long, val packages: List<TokenPackage>, val entries: List<TokenEntry>)

/** Venta de tokens. [sellerId]: organización de STUVVION que cobra, con su propia cuenta de Nuvei. */
class TokenShop(val sellerId: UUID?, packages: List<TokenPackage>, val vatPercent: BigDecimal) {
    val packages = if (sellerId == null) emptyList() else packages
}

/** Saldo de tokens. El pago confirmado por Nuvei los activa solo, sin intervención de nadie; al agotarse, la IA deja de responder. */
class TokenService(private val repo: TokenRepository, private val shop: TokenShop, private val tx: TransactionRunner, private val clock: Clock) : ReceivableListener {
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    suspend fun status(organizationId: UUID): TokenBalance =
        TokenBalance((repo.balance(organizationId) - repo.reserved(organizationId, now().minus(CALL_LIMIT))).coerceAtLeast(0), shop.packages, repo.entries(organizationId, 50))

    /** [issue] crea el cobro. Los tokens se acreditan cuando se pague. */
    suspend fun buy(organizationId: UUID, key: String, tokens: Long, email: String, by: String, issue: suspend (UUID, String, ChargeOrder) -> IssuedCharge): IssuedCharge {
        val seller = shop.sellerId ?: throw ConflictException("AI tokens are not on sale")
        val pack = shop.packages.find { it.tokens == tokens } ?: throw InvalidInputException("unknown token package")
        if (key.trim().length !in 8..100) throw InvalidInputException("Idempotency-Key must have 8-100 characters")
        // Todos los compradores comparten la organización vendedora: la clave se separa por comprador.
        val scoped = MessageDigest.getInstance("SHA-256").digest("$organizationId:${key.trim()}".toByteArray()).joinToString("") { "%02x".format(it) }
        return tx.inTransaction {
            val charge = issue(seller, scoped, ChargeOrder("IA-${scoped.take(16)}", email, email, "${"%,d".format(java.util.Locale.GERMANY, pack.tokens)} tokens de IA", pack.amountCents, shop.vatPercent))
            repo.insertPurchase(TokenPurchase(charge.obligationId, organizationId, pack.tokens, by, now()))
            charge
        }
    }

    override suspend fun paid(payment: PaidReceivable) { repo.purchase(payment.obligationId)?.let { repo.insertEntry(it.organizationId, EntryKind.PURCHASE, payment.obligationId, it.tokens, payment.at) } }

    /** Si ya se gastaron, el saldo queda negativo y la próxima compra lo cubre primero. */
    override suspend fun refunded(payment: PaidReceivable) { repo.purchase(payment.obligationId)?.let { repo.insertEntry(it.organizationId, EntryKind.REFUND, payment.obligationId, -it.tokens, payment.at) } }

    /**
     * Aparta el máximo que la consulta puede gastar, la ejecuta y cobra lo que gastó de verdad. Si falla, no cobra nada.
     * Una reserva sin cerrar (el servidor se detuvo) deja de contar a los [CALL_LIMIT].
     */
    suspend fun <T : ModelReply> spend(organizationId: UUID, actor: String, operation: AiOperation, model: String, maximum: Long, call: suspend () -> T): T {
        val reservation = AiCall(UUID.randomUUID(), organizationId, actor, operation, model, maximum, now())
        tx.inTransaction {
            repo.lock(organizationId)
            if (repo.balance(organizationId) - repo.reserved(organizationId, reservation.at.minus(CALL_LIMIT)) < maximum) throw InsufficientTokensException()
            repo.insertCall(reservation)
        }
        var reply: T? = null
        try {
            return call().also { reply = it }
        } finally {
            withContext(NonCancellable) { finish(reservation, reply) }
        }
    }

    private suspend fun finish(call: AiCall, reply: ModelReply?) = tx.inTransaction {
        val used = reply?.let { it.inputTokens + it.outputTokens } ?: 0
        val at = now()
        repo.lock(call.organizationId) // otra consulta podría leer el saldo antes del cobro y la reserva después de cerrarse
        if (repo.finishCall(call.id, reply, at) && used > 0) repo.insertEntry(call.organizationId, EntryKind.USAGE, call.id, -used, at)
    }

    private companion object { val CALL_LIMIT: Duration = Duration.ofMinutes(5) }
}
