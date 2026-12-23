package org.stuvvion.stuvpayments.audit.application

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.audit.domain.ActivityAlert
import org.stuvvion.stuvpayments.audit.domain.AlertKind
import org.stuvvion.stuvpayments.audit.domain.DailyActivity
import org.stuvvion.stuvpayments.shared.application.Mail
import org.stuvvion.stuvpayments.shared.application.MailSender
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException
import org.stuvvion.stuvpayments.shared.domain.ProviderException

/** Alerta sin enviar, con el correo de su organización. */
class PendingAlert(val alert: ActivityAlert, val to: String)

interface AlertRepository {
    suspend fun activity(from: Instant, until: Instant): List<DailyActivity>
    /** Una por persona, motivo y día. Si ya existe, actualiza la cuenta, y la vuelve a abrir si llegó al doble de lo revisado. */
    suspend fun raise(activity: DailyActivity, kind: AlertKind, count: Long, day: LocalDate, at: Instant)
    suspend fun unsent(since: Instant): List<PendingAlert>
    suspend fun markSent(alert: ActivityAlert, at: Instant)
    /** Primero las que están por revisar. */
    suspend fun list(organizationId: UUID, limit: Int): List<ActivityAlert>
    suspend fun exists(organizationId: UUID, id: UUID): Boolean
    /** false si ya estaba revisada. */
    suspend fun review(id: UUID, note: String, by: String, at: Instant): Boolean
    suspend fun email(organizationId: UUID): String?
    suspend fun saveEmail(organizationId: UUID, email: String)
}

/** Avisa de actividad poco común. Solo avisa: no bloquea a nadie. */
class AlertService(private val repo: AlertRepository, private val audit: AuditService, private val mail: MailSender, private val clock: Clock) {
    val mailConfigured get() = mail.configured
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    /** Repasa el día en curso y, justo después de medianoche, también el anterior. */
    suspend fun scan() {
        val now = now()
        for (day in setOf(day(now.minus(OVERLAP)), day(now))) {
            for (a in repo.activity(EcuadorTime.startOf(day), EcuadorTime.startOf(day.plusDays(1)))) for ((kind, n) in a.unusual()) repo.raise(a, kind, n, day, now)
        }
        if (mail.configured) for (p in repo.unsent(now.minus(GIVE_UP))) {
            try { mail.send(UUID.nameUUIDFromBytes("${p.alert.id}:${p.alert.reopened}".toByteArray()), p.mail()) } catch (_: ProviderException) { continue } // se reintenta en el siguiente repaso
            repo.markSent(p.alert, now)
        }
    }

    private fun PendingAlert.mail() = Mail(
        "STUV PAYMENTS", null, to, "Revisa la actividad de ${alert.email ?: alert.actor}",
        "${alert.email ?: alert.actor} ${describe(alert.kind, alert.count)} el ${alert.day}.\n\nPuede ser normal. Compruébalo en STUV PAYMENTS, en Alertas, donde también está la bitácora. No se ha bloqueado a nadie.",
    )

    suspend fun list(organizationId: UUID, reader: String, owner: Boolean, limit: Int): List<ActivityAlert> {
        audit.authorize(organizationId, reader, owner)
        return repo.list(organizationId, limit.coerceIn(1, 200))
    }

    suspend fun review(organizationId: UUID, id: UUID, note: String, by: String) {
        val clean = note.trim()
        if (clean.length !in 5..500 || clean.any { it.isISOControl() && it != '\n' }) throw InvalidInputException("note must have 5-500 characters")
        if (!repo.exists(organizationId, id)) throw NotFoundException("alert")
        if (!repo.review(id, clean, by, now())) throw ConflictException("the alert is already reviewed")
    }

    suspend fun email(organizationId: UUID): String = repo.email(organizationId).orEmpty()

    suspend fun saveEmail(organizationId: UUID, email: String): String {
        val clean = email.trim()
        if (clean.isNotEmpty() && (clean.length > 250 || !EMAIL.matches(clean))) throw InvalidInputException("email is not valid")
        repo.saveEmail(organizationId, clean)
        return clean
    }

    private fun day(at: Instant): LocalDate = EcuadorTime.local(at).toLocalDate()

    private companion object {
        val OVERLAP: Duration = Duration.ofMinutes(15)
        val GIVE_UP: Duration = Duration.ofDays(1)
        val EMAIL = Regex("^[^\\s@,;<>]+@[^\\s@,;<>]+\\.[^\\s@,;<>]+$")

        fun describe(kind: AlertKind, n: Long) = when (kind) {
            AlertKind.REFUNDS -> "devolvió $n pagos"
            AlertKind.CANCELLATIONS -> "anuló $n cobros"
            AlertKind.DENIED -> "intentó $n veces algo que no tiene permitido"
            AlertKind.DOWNLOADS -> "descargó $n reportes"
            AlertKind.MANY_IPS -> "trabajó desde $n direcciones de internet distintas"
            AlertKind.ERASURES -> "eliminó datos personales $n veces"
        }
    }
}
