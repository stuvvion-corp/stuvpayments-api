package org.stuvvion.stuvpayments.collections.application

import java.time.LocalDate
import java.util.UUID
import org.stuvvion.stuvpayments.accounts.api.NuveiAccountsApi
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.collections.api.ChargeOrder
import org.stuvvion.stuvpayments.collections.api.IncidentBrief
import org.stuvvion.stuvpayments.collections.api.IssuedCharge
import org.stuvvion.stuvpayments.collections.api.PublicCharge
import org.stuvvion.stuvpayments.collections.api.ReceivableBrief
import org.stuvvion.stuvpayments.collections.api.ReceivableFilter
import org.stuvvion.stuvpayments.collections.api.ReceivableMatches
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.collections.domain.Obligation

class ReceivablesFacade(private val repo: CollectionRepository, private val obligations: ObligationService, private val links: PaymentLinkService, private val accounts: NuveiAccountsApi) : ReceivablesApi {
    override suspend fun issue(organizationId: UUID, idempotencyKey: String, order: ChargeOrder): IssuedCharge = obligations.create(
        organizationId, idempotencyKey, NewObligation(order.reference, order.payerName, order.payerEmail, order.concept, order.amountCents, order.vatPercent, null), checkBuyer = false,
    ).let { IssuedCharge(it.id, links.pageUrl(it)) }

    override suspend fun setBuyer(organizationId: UUID, obligationId: UUID, buyer: Buyer) = obligations.setBuyer(organizationId, obligationId, buyer)

    override suspend fun brief(organizationId: UUID, obligationId: UUID): ReceivableBrief? = repo.obligation(organizationId, obligationId)?.brief()

    override suspend fun publicCharge(token: String): PublicCharge? = repo.obligationByToken(token)?.let { PublicCharge(it.organizationId, it.id, merchant(it.organizationId), it.concept, it.reference, repo.privacyUrl(it.organizationId)) }
    override suspend fun merchant(organizationId: UUID): String = accounts.displayName(organizationId).orEmpty()

    override suspend fun incident(organizationId: UUID, incidentId: UUID): IncidentBrief? = repo.incident(organizationId, incidentId)?.let { i ->
        IncidentBrief(i.kind.name, i.detail, i.createdAt, i.resolvedAt != null, i.obligationId?.let { brief(organizationId, it) })
    }

    override suspend fun pendingDueOn(organizationId: UUID, date: LocalDate, after: UUID?, limit: Int): List<ReceivableBrief> =
        repo.pendingDueOn(organizationId, date, after, limit).map { it.brief() }

    override suspend fun search(organizationId: UUID, filter: ReceivableFilter, limit: Int): ReceivableMatches =
        repo.search(organizationId, filter, limit.coerceIn(1, 200)).let { ReceivableMatches(it.count, it.totalCents, it.items.map { o -> o.brief() }) }

    private fun Obligation.brief() = ReceivableBrief(id, reference, payerName, payerEmail, concept, amountCents, dueDate, status.name, createdAt, links.pageUrl(this), vatPercent, buyer)
}
