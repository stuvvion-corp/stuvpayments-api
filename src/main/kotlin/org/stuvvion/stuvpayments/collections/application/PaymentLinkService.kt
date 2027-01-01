package org.stuvvion.stuvpayments.collections.application

import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.accounts.api.GatewayAccountsApi
import org.stuvvion.stuvpayments.collections.domain.Obligation
import org.stuvvion.stuvpayments.collections.domain.ObligationStatus
import org.stuvvion.stuvpayments.collections.domain.Payment
import org.stuvvion.stuvpayments.collections.domain.PaymentLink
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException
import org.stuvvion.stuvpayments.shared.domain.ProviderException

/** [payment]: el que cubrió la deuda, si está pagada. */
class PayerView(val obligation: Obligation, val merchant: String, val payment: Payment?, val privacyUrl: String)

/**
 * La página de pago es estable y se puede enviar por correo o WhatsApp; el enlace de Nuvei caduca y se pide al pulsar "Pagar".
 * Hay como máximo un enlace vivo por obligación. Tras caducar se espera [GRACE] antes de pedir otro, por si el pagador ya estaba pagando.
 */
class PaymentLinkService(
    private val repo: CollectionRepository, private val accounts: GatewayAccountsApi, private val gateway: LinkGateway, private val tx: TransactionRunner,
    private val clock: Clock, publicUrl: String,
) {
    private val base = publicUrl.trimEnd('/')

    fun pageUrl(o: Obligation) = "$base/p/${o.publicToken}"

    suspend fun view(token: String): PayerView {
        val o = repo.obligationByToken(token) ?: throw NotFoundException("obligation")
        val payment = if (o.status == ObligationStatus.PAID) repo.payments(o.id).firstOrNull { !it.excess } else null
        return PayerView(o, accounts.displayName(o.organizationId).orEmpty(), payment, repo.privacyUrl(o.organizationId))
    }

    /** Dirección de Nuvei donde se paga. */
    suspend fun checkout(token: String, payer: PayerDevice = PayerDevice()): String {
        val found = repo.obligationByToken(token) ?: throw NotFoundException("obligation")
        val credentials = accounts.active(found.organizationId) ?: throw ConflictException("card payments are not enabled")
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val (obligation, link) = tx.inTransaction {
            val o = repo.lockObligation(found.id)!!
            if (o.status != ObligationStatus.PENDING) throw ConflictException("obligation is not pending")
            val current = repo.openLink(o.id)
            if (current != null) {
                if (current.url != null && now.isBefore(current.expiresAt.minus(MARGIN))) return@inTransaction o to current
                val busyUntil = if (current.url == null) current.createdAt.plus(CREATION_LIMIT) else current.expiresAt.plus(GRACE)
                if (now.isBefore(busyUntil)) throw ConflictException("a payment may be in progress, try again in a few minutes")
                repo.closeLink(current.id)
            }
            o to PaymentLink(UUID.randomUUID(), o.organizationId, o.id, null, true, now, now.plus(LIFETIME), credentials.accountId).also { repo.insertLink(it) }
        }
        link.url?.let { return it }
        val url = try {
            gateway.create(LinkRequest(credentials, link, obligation, LIFETIME.seconds, pageUrl(obligation), payer))
        } catch (e: ProviderException) {
            repo.closeLink(link.id) // si Nuvei llegó a crearlo, nadie tiene su dirección
            throw e
        }
        repo.setLinkUrl(link.id, url)
        return url
    }

    companion object {
        val LIFETIME: Duration = Duration.ofHours(1)
        val GRACE: Duration = Duration.ofMinutes(10)
        val MARGIN: Duration = Duration.ofMinutes(2)
        val CREATION_LIMIT: Duration = Duration.ofMinutes(1)
    }
}
