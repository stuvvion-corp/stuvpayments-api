package org.stuvvion.stuvpayments.ai.application

import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.stuvvion.stuvpayments.ai.domain.AiCall
import org.stuvvion.stuvpayments.ai.domain.AiOperation
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.InsufficientTokensException

/** [limit] 0: el plan no incluye IA. [renewsOn]: día (UTC) en que vuelve a contar desde cero. */
class TokenBalance(val limit: Long, val used: Long, val available: Long, val renewsOn: LocalDate)

/**
 * Límite mensual de tokens según el plan de Management. Al alcanzarlo la IA deja de responder. El mes es el calendario en UTC, el mismo con
 * el que Management mide y factura el consumo.
 */
class TokenService(private val repo: TokenRepository, private val plan: AiPlan, private val sink: UsageSink, private val tx: TransactionRunner, private val clock: Clock) {
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)
    private fun month() = LocalDate.now(clock.withZone(ZoneOffset.UTC)).withDayOfMonth(1)
    private fun monthStart() = month().atStartOfDay().toInstant(ZoneOffset.UTC)

    suspend fun status(organizationId: UUID): TokenBalance {
        val limit = plan.monthlyTokens(organizationId)
        val used = repo.used(organizationId, monthStart())
        val available = (limit - used - repo.reserved(organizationId, now().minus(CALL_LIMIT))).coerceAtLeast(0)
        return TokenBalance(limit, used, available, month().plusMonths(1))
    }

    /**
     * Aparta el máximo que la consulta puede gastar, la ejecuta y anota lo que gastó de verdad. Si falla, no cuenta nada.
     * Una reserva sin cerrar (el servidor se detuvo) deja de contar a los [CALL_LIMIT].
     */
    suspend fun <T : ModelReply> spend(organizationId: UUID, actor: String, operation: AiOperation, model: String, maximum: Long, call: suspend () -> T): T {
        val limit = plan.monthlyTokens(organizationId) // fuera de la transacción: puede ir a Management
        val reservation = AiCall(UUID.randomUUID(), organizationId, actor, operation, model, maximum, now())
        tx.inTransaction {
            repo.lock(organizationId)
            if (limit - repo.used(organizationId, monthStart()) - repo.reserved(organizationId, reservation.at.minus(CALL_LIMIT)) < maximum) throw InsufficientTokensException()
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
        repo.lock(call.organizationId) // otra consulta podría leer lo gastado antes de anotarlo y la reserva después de cerrarse
        repo.finishCall(call.id, reply, now())
    }

    /** Repetir un envío no duplica el consumo: cada evento lleva el id de su consulta. */
    suspend fun reportUsage() {
        if (!sink.configured) return
        val pending = repo.unreported(BATCH)
        if (pending.isEmpty()) return
        val done = sink.report(pending)
        if (done.isNotEmpty()) repo.markReported(done, now())
    }

    private companion object {
        val CALL_LIMIT: Duration = Duration.ofMinutes(5)
        const val BATCH = 500
    }
}
