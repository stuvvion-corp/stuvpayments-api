package org.stuvvion.stuvpayments.reminders.application

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import org.stuvvion.stuvpayments.accounts.api.NuveiAccountsApi
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.collections.api.ReceivableBrief
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.reminders.domain.Reminder
import org.stuvvion.stuvpayments.reminders.domain.ReminderRule
import org.stuvvion.stuvpayments.reminders.domain.ReminderStatus
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException
import org.stuvvion.stuvpayments.shared.domain.ProviderException

class Mail(val fromName: String, val replyTo: String?, val to: String, val subject: String, val text: String)

interface MailSender {
    val configured: Boolean
    /** Repetir la misma [key] no envía otro correo. @throws ProviderException */
    suspend fun send(key: UUID, mail: Mail)
}

interface ReminderRepository {
    suspend fun rule(organizationId: UUID): ReminderRule?
    suspend fun save(rule: ReminderRule)
    suspend fun enabledRules(): List<ReminderRule>
    /** false si ese cobro ya tiene el recordatorio de ese día. */
    suspend fun insert(r: Reminder): Boolean
    /** Toma un automático fallido o interrumpido para reintentarlo, o null si no toca. */
    suspend fun retry(obligationId: UUID, offsetDay: Int, idleSince: Instant, maxAttempts: Int, at: Instant): Reminder?
    suspend fun finish(id: UUID, status: ReminderStatus, at: Instant)
    suspend fun list(organizationId: UUID, obligationId: UUID): List<Reminder>
    suspend fun manualSince(obligationId: UUID, since: Instant): Int
    /** Quita el correo de los ya enviados. */
    suspend fun eraseRecipient(obligationId: UUID)
    /** Serializa los envíos manuales de un cobro. */
    suspend fun lock(obligationId: UUID)
}

class ReminderService(
    private val repo: ReminderRepository, private val receivables: ReceivablesApi, private val accounts: NuveiAccountsApi, private val mail: MailSender, private val tx: TransactionRunner, private val clock: Clock,
    /** Entre correos automáticos: Resend limita las peticiones por segundo de toda la cuenta. */
    private val pause: Duration = Duration.ofMillis(600),
) : PersonalDataHolder {
    private val log = LoggerFactory.getLogger(javaClass)
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)
    val mailConfigured get() = mail.configured

    suspend fun rule(organizationId: UUID): ReminderRule? = repo.rule(organizationId)
    override suspend fun erase(obligationId: UUID, complete: Boolean) = repo.eraseRecipient(obligationId)

    suspend fun save(rule: ReminderRule): ReminderRule = ReminderRule.validated(rule.copy(updatedAt = now())).also {
        if (it.enabled && !mail.configured) throw ConflictException("email is not configured")
        repo.save(it)
    }

    suspend fun list(organizationId: UUID, obligationId: UUID): List<Reminder> {
        receivables.brief(organizationId, obligationId) ?: throw NotFoundException("obligation")
        return repo.list(organizationId, obligationId)
    }

    /** Correo que una persona revisó. Va siempre a la dirección del cobro, con su enlace de pago. */
    suspend fun sendNow(organizationId: UUID, obligationId: UUID, text: String, by: String, replyTo: String?): Reminder {
        if (!mail.configured) throw ConflictException("email is not configured")
        val body = text.trim()
        if (body.length !in 20..3000) throw InvalidInputException("text must have 20-3000 characters")
        val now = now()
        val (o, r) = tx.inTransaction {
            repo.lock(obligationId)
            val o = receivables.brief(organizationId, obligationId) ?: throw NotFoundException("obligation")
            if (o.status != "PENDING") throw ConflictException("obligation is not pending")
            if (repo.manualSince(obligationId, now.minus(Duration.ofDays(1))) >= MANUAL_PER_DAY) throw ConflictException("too many reminders today")
            o to Reminder(UUID.randomUUID(), organizationId, obligationId, null, o.dueDate, o.payerEmail, by, ReminderStatus.SENDING, 1, now).also { repo.insert(it) }
        }
        val linked = if (o.paymentUrl in body) body else "$body\n\nPuedes pagar aquí: ${o.paymentUrl}"
        val merchant = accounts.displayName(organizationId).orEmpty()
        val address = repo.rule(organizationId)?.replyTo ?: replyTo
        if (!deliver(r, Mail(merchant, address, o.payerEmail, ReminderRule.fill(ReminderRule.DEFAULT_SUBJECT, o, merchant), linked))) throw ProviderException("email failed")
        return r.copy(status = ReminderStatus.SENT)
    }

    /** Envía los automáticos que tocan hoy. Se puede llamar cuantas veces se quiera y desde varios servidores. */
    suspend fun sendDue() {
        val now = now()
        val local = now.atZone(ECUADOR)
        if (!mail.configured || local.hour !in SENDING_HOURS) return
        for (rule in repo.enabledRules()) {
            // Sin cuenta de Nuvei activa el enlace no sirve para pagar.
            if (accounts.active(rule.organizationId) == null) continue
            val merchant = accounts.displayName(rule.organizationId).orEmpty()
            for (day in rule.days) try {
                sendDay(rule, merchant, day, local.toLocalDate().minusDays(day.toLong()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("reminders of {} failed: {}", rule.organizationId, e.javaClass.simpleName)
            }
        }
    }

    private suspend fun sendDay(rule: ReminderRule, merchant: String, day: Int, due: LocalDate) {
        var after: UUID? = null
        while (true) {
            val page = receivables.pendingDueOn(rule.organizationId, due, after, PAGE)
            for (o in page) {
                val at = now()
                val fresh = Reminder(UUID.randomUUID(), rule.organizationId, o.id, day, o.dueDate, o.payerEmail, "auto", ReminderStatus.SENDING, 1, at)
                val r = if (repo.insert(fresh)) fresh else repo.retry(o.id, day, at.minus(STUCK), MAX_ATTEMPTS, at) ?: continue
                // Pudo pagarse mientras se enviaban los anteriores.
                if (receivables.brief(rule.organizationId, o.id)?.status != "PENDING") { repo.finish(r.id, ReminderStatus.FAILED, at); continue }
                deliver(r, message(rule, o, merchant))
                delay(pause.toMillis())
            }
            if (page.size < PAGE) return
            after = page.last().id
        }
    }

    private fun message(rule: ReminderRule, o: ReceivableBrief, merchant: String) =
        Mail(merchant, rule.replyTo, o.payerEmail, ReminderRule.fill(rule.subject, o, merchant), ReminderRule.fill(rule.body, o, merchant))

    private suspend fun deliver(r: Reminder, m: Mail): Boolean {
        val sent = try { mail.send(r.id, m); true } catch (_: ProviderException) { false }
        repo.finish(r.id, if (sent) ReminderStatus.SENT else ReminderStatus.FAILED, now())
        return sent
    }

    private companion object {
        val ECUADOR: ZoneId = ZoneId.of("America/Guayaquil")
        val SENDING_HOURS = 9..18
        val STUCK: Duration = Duration.ofMinutes(10)
        const val MAX_ATTEMPTS = 3
        const val MANUAL_PER_DAY = 3
        const val PAGE = 200
    }
}
