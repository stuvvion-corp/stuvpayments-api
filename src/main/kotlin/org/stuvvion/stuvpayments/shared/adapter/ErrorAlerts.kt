package org.stuvvion.stuvpayments.shared.adapter

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import jakarta.annotation.PostConstruct
import jakarta.annotation.PreDestroy
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.reactor.mono
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.stuvvion.stuvpayments.shared.application.Mail
import org.stuvvion.stuvpayments.shared.application.MailSender

/**
 * Avisa por correo a quien opera la plataforma de los errores internos, como mucho cada 15 minutos. Solo manda el texto fijo de cada registro
 * y cuántas veces salió, nunca sus datos: el detalle se lee en los registros del servidor. Sin dirección o sin correo configurado no hace nada.
 */
class ErrorAlerts(private val mail: MailSender, private val to: String, private val clock: Clock) : AppenderBase<ILoggingEvent>() {
    private val pending = ConcurrentHashMap<String, Int>()
    private val root get() = LoggerFactory.getLogger(OWN) as Logger

    @PostConstruct fun attach() {
        context = root.loggerContext
        start()
        root.addAppender(this)
    }

    @PreDestroy fun detach() {
        root.detachAppender(this)
        stop()
    }

    override fun append(event: ILoggingEvent) {
        // El propio aviso no cuenta: si el correo falla no debe generar otro.
        if (event.level.isGreaterOrEqual(Level.ERROR) && event.loggerName != javaClass.name) pending.merge(event.message, 1, Int::plus)
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT15M")
    fun scheduled() = mono { send() }

    /** Si el envío falla, lo pendiente se conserva para el siguiente. */
    suspend fun send() {
        if (to.isBlank() || !mail.configured || pending.isEmpty()) return
        val batch = pending.keys.toList().mapNotNull { key -> pending.remove(key)?.let { key to it } }
        val lines = batch.sortedByDescending { it.second }.joinToString("\n") { "${it.second} × ${it.first}" }
        try {
            mail.send(UUID.randomUUID(), Mail("STUVVION Payments", null, to, "Errores internos en STUVVION Payments", "Desde el último aviso (hasta ${clock.instant()}):\n\n$lines\n\nEl detalle está en los registros de stuvpayments-api."))
        } catch (e: Exception) {
            batch.forEach { pending.merge(it.first, it.second, Int::plus) }
            LoggerFactory.getLogger(javaClass).warn("error alert not sent: {}", e.javaClass.simpleName)
        }
    }

    private companion object { const val OWN = "org.stuvvion" }
}
