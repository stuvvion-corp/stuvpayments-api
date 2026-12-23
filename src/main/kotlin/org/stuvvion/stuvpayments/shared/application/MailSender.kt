package org.stuvvion.stuvpayments.shared.application

import java.util.UUID

class Mail(val fromName: String, val replyTo: String?, val to: String, val subject: String, val text: String)

interface MailSender {
    val configured: Boolean
    /** Repetir la misma [key] no envía otro correo. @throws org.stuvvion.stuvpayments.shared.domain.ProviderException */
    suspend fun send(key: UUID, mail: Mail)
}
