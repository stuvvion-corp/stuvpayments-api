package org.stuvvion.stuvpayments

import java.time.Clock
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.stuvvion.stuvpayments.shared.adapter.ErrorAlerts
import org.stuvvion.stuvpayments.shared.application.Mail
import org.stuvvion.stuvpayments.shared.application.MailSender
import org.stuvvion.stuvpayments.shared.domain.ProviderException

class ErrorAlertsTest {
    private val sent = mutableListOf<Mail>()
    private var down = false
    private val mail = object : MailSender {
        override val configured = true
        override suspend fun send(key: UUID, mail: Mail) { if (down) throw ProviderException("email failed"); sent += mail }
    }

    @Test fun `errors are summarised without their data and kept while the mail fails`() = runTest {
        val alerts = ErrorAlerts(mail, "ops@example.com", Clock.systemUTC()).apply { attach() }
        try {
            val log = LoggerFactory.getLogger("org.stuvvion.stuvpayments.Demo")
            alerts.send()
            log.warn("not an error")
            log.error("invoice of payment {} failed", "secret-1")
            log.error("invoice of payment {} failed", "secret-2")
            down = true; alerts.send()
            down = false; alerts.send(); alerts.send()
            assertEquals(1, sent.size)
            assertTrue("2 × invoice of payment {} failed" in sent[0].text)
            assertFalse("secret" in sent[0].text || "not an error" in sent[0].text)
        } finally { alerts.detach() }
    }
}
