package org.stuvvion.stuvpayments.collections.adapter.persistence

import io.r2dbc.spi.Readable
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitOne
import org.springframework.r2dbc.core.awaitOneOrNull
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.collections.api.BuyerIdType
import org.stuvvion.stuvpayments.collections.api.ReceivableFilter
import org.stuvvion.stuvpayments.collections.api.ReceivableOrder
import org.stuvvion.stuvpayments.collections.application.CollectionRepository
import org.stuvvion.stuvpayments.collections.application.FoundObligations
import org.stuvvion.stuvpayments.collections.application.StoredObligation
import org.stuvvion.stuvpayments.collections.domain.*
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcCollectionRepository(private val db: DatabaseClient) : CollectionRepository {

    override suspend fun insertObligation(o: Obligation, idempotencyKey: String, requestHash: String): Boolean = db.sql(
        """INSERT INTO obligation (id, org_id, reference, public_token, idempotency_key, request_hash, payer_name, payer_email, concept, amount_cents, vat_percent, due_date, status, created_at, updated_at, buyer_id_type, buyer_id, buyer_name, buyer_address, return_url)
           VALUES (:id, :org, :ref, :token, :key, :hash, :name, :email, :concept, :amount, :vat, :due, :status, :at, :at, :buyerType, :buyerId, :buyerName, :buyerAddress, :returnUrl) ON CONFLICT DO NOTHING""",
    ).bind("id", o.id).bind("org", o.organizationId).bind("ref", o.reference).bind("token", o.publicToken).bind("key", idempotencyKey).bind("hash", requestHash)
        .bind("name", o.payerName).bind("email", o.payerEmail).bind("concept", o.concept).bind("amount", o.amountCents).bind("vat", o.vatPercent)
        .bindOrNull("due", o.dueDate).bind("status", o.status.name).bind("at", o.createdAt.utc())
        .buyer(o.buyer).bindOrNull("returnUrl", o.returnUrl).fetch().awaitRowsUpdated() == 1L

    override suspend fun byIdempotencyKey(organizationId: UUID, key: String): StoredObligation? =
        db.sql("SELECT * FROM obligation WHERE org_id = :org AND idempotency_key = :key").bind("org", organizationId).bind("key", key)
            .map { r, _ -> StoredObligation(r.obligation(), r.text("request_hash")) }.awaitOneOrNull()

    override suspend fun obligation(organizationId: UUID, id: UUID): Obligation? =
        db.sql("SELECT * FROM obligation WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.obligation() }.awaitOneOrNull()

    override suspend fun obligationByReference(organizationId: UUID, reference: String): Obligation? =
        db.sql("SELECT * FROM obligation WHERE org_id = :org AND reference = :ref").bind("org", organizationId).bind("ref", reference).map { r, _ -> r.obligation() }.awaitOneOrNull()

    override suspend fun obligationByToken(token: String): Obligation? =
        db.sql("SELECT * FROM obligation WHERE public_token = :token").bind("token", token).map { r, _ -> r.obligation() }.awaitOneOrNull()

    override suspend fun lockObligation(id: UUID): Obligation? =
        db.sql("SELECT * FROM obligation WHERE id = :id FOR UPDATE").bind("id", id).map { r, _ -> r.obligation() }.awaitOneOrNull()

    override suspend fun setPayer(id: UUID, name: String, email: String, at: Instant) {
        db.sql("UPDATE obligation SET payer_name = :name, payer_email = :email, updated_at = :at WHERE id = :id")
            .bind("name", name).bind("email", email).bind("at", at.utc()).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun setBuyer(id: UUID, buyer: Buyer, at: Instant) {
        db.sql("UPDATE obligation SET buyer_id_type = :buyerType, buyer_id = :buyerId, buyer_name = :buyerName, buyer_address = :buyerAddress, updated_at = :at WHERE id = :id")
            .buyer(buyer).bind("at", at.utc()).bind("id", id).fetch().awaitRowsUpdated()
    }

    private fun DatabaseClient.GenericExecuteSpec.buyer(b: Buyer?) =
        bindOrNull("buyerType", b?.idType?.name).bindOrNull("buyerId", b?.idNumber).bindOrNull("buyerName", b?.name).bindOrNull("buyerAddress", b?.address)

    override suspend fun setStatus(id: UUID, status: ObligationStatus, at: Instant) {
        db.sql("UPDATE obligation SET status = :status, updated_at = :at WHERE id = :id").bind("status", status.name).bind("at", at.utc()).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun obligations(organizationId: UUID, status: ObligationStatus?, before: Obligation?, limit: Int): List<Obligation> {
        val where = buildString {
            append("org_id = :org")
            if (status != null) append(" AND status = :status")
            if (before != null) append(" AND (created_at, id) < (:at, :id)")
        }
        var spec = db.sql("SELECT * FROM obligation WHERE $where ORDER BY created_at DESC, id DESC LIMIT :limit").bind("org", organizationId).bind("limit", limit)
        if (status != null) spec = spec.bind("status", status.name)
        if (before != null) spec = spec.bind("at", before.createdAt.utc()).bind("id", before.id)
        return spec.map { r, _ -> r.obligation() }.flow().toList()
    }

    override suspend fun summary(organizationId: UUID): CollectionSummary = db.sql(
        """SELECT o.*, p.*, i.* FROM
             (SELECT count(*) AS pending, coalesce(sum(amount_cents), 0)::bigint AS pending_cents, count(*) FILTER (WHERE due_date < d.today) AS overdue,
                     coalesce(sum(amount_cents) FILTER (WHERE due_date < d.today), 0)::bigint AS overdue_cents
                FROM obligation, (SELECT (now() AT TIME ZONE 'America/Guayaquil')::date AS today) d WHERE org_id = :org AND status = 'PENDING') o,
             (SELECT count(*) AS unsettled, coalesce(sum(amount_cents), 0)::bigint AS unsettled_cents FROM payment WHERE org_id = :org AND settled_at IS NULL AND status = 'APPROVED') p,
             (SELECT count(*) AS incidents FROM incident WHERE org_id = :org AND resolved_at IS NULL) i""",
    ).bind("org", organizationId).map { r, _ ->
        CollectionSummary(r.long("pending"), r.long("pending_cents"), r.long("overdue"), r.long("overdue_cents"), r.long("unsettled"), r.long("unsettled_cents"), r.long("incidents"))
    }.awaitOne()

    override suspend fun pendingDueOn(organizationId: UUID, date: LocalDate, after: UUID?, limit: Int): List<Obligation> {
        val spec = db.sql("SELECT * FROM obligation WHERE org_id = :org AND status = 'PENDING' AND due_date = :date${if (after == null) "" else " AND id > :after"} ORDER BY id LIMIT :limit")
            .bind("org", organizationId).bind("date", date).bind("limit", limit)
        return (if (after == null) spec else spec.bind("after", after)).map { r, _ -> r.obligation() }.flow().toList()
    }

    override suspend fun search(organizationId: UUID, filter: ReceivableFilter, limit: Int): FoundObligations {
        val where = mutableListOf("o.org_id = :org")
        val values = mutableMapOf<String, Any>("org" to organizationId)
        fun add(value: Any?, name: String, condition: String) { if (value != null) { where += condition; values[name] = value } }
        add(filter.status, "status", "o.status = :status")
        add(filter.minDaysOverdue, "overdue", "o.status = 'PENDING' AND o.due_date <= (now() AT TIME ZONE '$ZONE')::date - CAST(:overdue AS int)")
        add(filter.dueFrom, "dueFrom", "o.due_date >= :dueFrom")
        add(filter.dueTo, "dueTo", "o.due_date <= :dueTo")
        add(filter.createdFrom, "createdFrom", "o.created_at >= (CAST(:createdFrom AS date)::timestamp AT TIME ZONE '$ZONE')")
        add(filter.createdTo, "createdTo", "o.created_at < ((CAST(:createdTo AS date) + 1)::timestamp AT TIME ZONE '$ZONE')")
        if (filter.paidFrom != null || filter.paidTo != null) {
            val from = filter.paidFrom?.let { values["paidFrom"] = it; " AND p.approved_at >= (CAST(:paidFrom AS date)::timestamp AT TIME ZONE '$ZONE')" }.orEmpty()
            val to = filter.paidTo?.let { values["paidTo"] = it; " AND p.approved_at < ((CAST(:paidTo AS date) + 1)::timestamp AT TIME ZONE '$ZONE')" }.orEmpty()
            where += "EXISTS (SELECT 1 FROM payment p WHERE p.obligation_id = o.id AND NOT p.excess AND p.status = 'APPROVED'$from$to)"
        }
        add(filter.payer, "payer", "position(lower(:payer) IN lower(o.payer_name)) > 0")
        add(filter.minCents, "min", "o.amount_cents >= :min")
        add(filter.maxCents, "max", "o.amount_cents <= :max")
        val order = when (filter.order) {
            ReceivableOrder.NEWEST -> "o.created_at DESC, o.id DESC"
            ReceivableOrder.OLDEST_DUE -> "o.due_date NULLS LAST, o.id"
            ReceivableOrder.LARGEST -> "o.amount_cents DESC, o.id"
        }
        fun query(sql: String) = values.entries.fold(db.sql("$sql FROM obligation o WHERE ${where.joinToString(" AND ")}" + if (sql == ROWS) " ORDER BY $order LIMIT :limit" else "")) { s, (k, v) -> s.bind(k, v) }
        val (count, total) = query("SELECT count(*) AS n, coalesce(sum(o.amount_cents), 0)::bigint AS total").map { r, _ -> r.long("n") to r.long("total") }.awaitOne()
        val items = if (count == 0L) emptyList() else query(ROWS).bind("limit", limit).map { r, _ -> r.obligation() }.flow().toList()
        return FoundObligations(count, total, items)
    }

    override suspend fun openLink(obligationId: UUID): PaymentLink? =
        db.sql("SELECT * FROM payment_link WHERE obligation_id = :id AND status = 'OPEN'").bind("id", obligationId).map { r, _ -> r.link() }.awaitOneOrNull()

    override suspend fun link(organizationId: UUID, id: UUID): PaymentLink? =
        db.sql("SELECT * FROM payment_link WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.link() }.awaitOneOrNull()

    override suspend fun insertLink(link: PaymentLink) {
        db.sql("INSERT INTO payment_link (id, org_id, obligation_id, url, status, created_at, expires_at, account_id) VALUES (:id, :org, :obligation, NULL, 'OPEN', :at, :expires, :account)")
            .bind("id", link.id).bind("org", link.organizationId).bind("obligation", link.obligationId).bind("at", link.createdAt.utc()).bind("expires", link.expiresAt.utc()).bindOrNull("account", link.accountId)
            .fetch().awaitRowsUpdated()
    }

    override suspend fun setLinkUrl(id: UUID, url: String) {
        db.sql("UPDATE payment_link SET url = :url WHERE id = :id").bind("url", url).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun closeLink(id: UUID) {
        db.sql("UPDATE payment_link SET status = 'CLOSED' WHERE id = :id").bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun insertNotice(organizationId: UUID, notice: ProviderNotice, at: Instant) {
        db.sql("INSERT INTO provider_notice (id, org_id, provider_tx, status, status_detail, dev_reference, amount_cents, received_at) VALUES (:id, :org, :tx, :status, :detail, :ref, :amount, :at)")
            .bind("id", UUID.randomUUID()).bind("org", organizationId).bind("tx", notice.providerTx).bind("status", notice.status).bindOrNull("detail", notice.statusDetail)
            .bindOrNull("ref", notice.devReference).bindOrNull("amount", notice.amountCents).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun wasReversed(organizationId: UUID, providerTx: String): Boolean =
        db.sql("SELECT status, status_detail FROM provider_notice WHERE org_id = :org AND provider_tx = :tx").bind("org", organizationId).bind("tx", providerTx)
            .map { r, _ -> ProviderNotice(providerTx, r.get("status", Int::class.javaObjectType)!!, r.get("status_detail", Int::class.javaObjectType), null, null, null) }
            .flow().toList().any { it.meaning == ProviderNotice.Meaning.REVERSED }

    override suspend fun paymentByTx(organizationId: UUID, providerTx: String): Payment? =
        db.sql("SELECT * FROM payment WHERE org_id = :org AND provider_tx = :tx").bind("org", organizationId).bind("tx", providerTx).map { r, _ -> r.payment() }.awaitOneOrNull()

    override suspend fun lockPaymentByTx(organizationId: UUID, providerTx: String): Payment? =
        db.sql("SELECT * FROM payment WHERE org_id = :org AND provider_tx = :tx FOR UPDATE").bind("org", organizationId).bind("tx", providerTx).map { r, _ -> r.payment() }.awaitOneOrNull()

    override suspend fun unsettled(organizationId: UUID, limit: Int): List<Payment> =
        db.sql("SELECT * FROM payment WHERE org_id = :org AND settled_at IS NULL AND status = 'APPROVED' ORDER BY approved_at LIMIT :limit").bind("org", organizationId).bind("limit", limit)
            .map { r, _ -> r.payment() }.flow().toList()

    override suspend fun payments(obligationId: UUID): List<Payment> =
        db.sql("SELECT * FROM payment WHERE obligation_id = :id ORDER BY approved_at").bind("id", obligationId).map { r, _ -> r.payment() }.flow().toList()

    override suspend fun insertPayment(p: Payment) {
        db.sql(
            """INSERT INTO payment (id, org_id, obligation_id, link_id, provider_tx, authorization_code, amount_cents, excess, status, approved_at, settled_at, net_cents, business_date, channel, recorded_by)
               VALUES (:id, :org, :obligation, :link, :tx, :code, :amount, :excess, :status, :at, :settled, :net, :day, :channel, :by)""",
        ).bind("id", p.id).bind("org", p.organizationId).bind("obligation", p.obligationId).bindOrNull("link", p.linkId).bind("tx", p.providerTx).bindOrNull("code", p.authorizationCode)
            .bind("amount", p.amountCents).bind("excess", p.excess).bind("status", p.status.name).bind("at", p.approvedAt.utc())
            .bindOrNull("settled", p.settledAt?.utc()).bindOrNull("net", p.netCents).bind("day", p.businessDate).bind("channel", p.channel.name).bindOrNull("by", p.recordedBy).fetch().awaitRowsUpdated()
    }

    override suspend fun payment(organizationId: UUID, id: UUID): Payment? =
        db.sql("SELECT * FROM payment WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.payment() }.awaitOneOrNull()

    override suspend fun setRefundRequested(id: UUID, at: Instant?) {
        db.sql("UPDATE payment SET refund_requested_at = :at WHERE id = :id").bindOrNull("at", at?.utc()).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun reversePayment(id: UUID, at: Instant, businessDate: LocalDate) {
        db.sql("UPDATE payment SET status = 'REVERSED', reversed_at = :at, reversed_business_date = :day WHERE id = :id").bind("at", at.utc()).bind("day", businessDate).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun settlePayment(id: UUID, netCents: Long, at: Instant) {
        db.sql("UPDATE payment SET settled_at = :at, net_cents = :net WHERE id = :id").bind("at", at.utc()).bind("net", netCents).bind("id", id).fetch().awaitRowsUpdated()
    }

    override suspend fun openIncident(organizationId: UUID, kind: IncidentKind, providerTx: String, obligationId: UUID?, detail: String, at: Instant) {
        db.sql(
            """INSERT INTO incident (id, org_id, kind, provider_tx, obligation_id, detail, created_at) VALUES (:id, :org, :kind, :tx, :obligation, :detail, :at)
               ON CONFLICT (org_id, kind, provider_tx) DO NOTHING""",
        ).bind("id", UUID.randomUUID()).bind("org", organizationId).bind("kind", kind.name).bind("tx", providerTx).bindOrNull("obligation", obligationId)
            .bind("detail", detail).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun incidents(organizationId: UUID, resolved: Boolean, limit: Int): List<Incident> =
        db.sql("SELECT * FROM incident WHERE org_id = :org AND (resolved_at IS NOT NULL) = :resolved ORDER BY created_at DESC LIMIT :limit")
            .bind("org", organizationId).bind("resolved", resolved).bind("limit", limit).map { r, _ -> r.incident() }.flow().toList()

    override suspend fun incident(organizationId: UUID, id: UUID): Incident? =
        db.sql("SELECT * FROM incident WHERE org_id = :org AND id = :id").bind("org", organizationId).bind("id", id).map { r, _ -> r.incident() }.awaitOneOrNull()

    override suspend fun resolveIncident(organizationId: UUID, id: UUID, by: String, resolution: String, at: Instant): Boolean =
        db.sql("UPDATE incident SET resolved_at = :at, resolved_by = :by, resolution = :text WHERE org_id = :org AND id = :id AND resolved_at IS NULL")
            .bind("at", at.utc()).bind("by", by).bind("text", resolution).bind("org", organizationId).bind("id", id).fetch().awaitRowsUpdated() == 1L

    override suspend fun lockTransaction(organizationId: UUID, providerTx: String) {
        db.sql("SELECT 1 AS locked FROM pg_advisory_xact_lock(hashtextextended(:key, 0))").bind("key", "$organizationId:$providerTx").map { _, _ -> true }.awaitOneOrNull()
    }

    override suspend fun requiresBuyer(organizationId: UUID): Boolean =
        db.sql("SELECT require_buyer FROM charge_settings WHERE org_id = :org").bind("org", organizationId).map { r, _ -> r.bool("require_buyer") }.awaitOneOrNull() ?: false

    override suspend fun saveRequiresBuyer(organizationId: UUID, required: Boolean) {
        db.sql("INSERT INTO charge_settings (org_id, require_buyer) VALUES (:org, :required) ON CONFLICT (org_id) DO UPDATE SET require_buyer = excluded.require_buyer").bind("org", organizationId).bind("required", required).fetch().awaitRowsUpdated()
    }

    override suspend fun privacyUrl(organizationId: UUID): String =
        db.sql("SELECT privacy_url FROM charge_settings WHERE org_id = :org").bind("org", organizationId).map { r, _ -> r.text("privacy_url") }.awaitOneOrNull().orEmpty()

    override suspend fun savePrivacyUrl(organizationId: UUID, url: String) {
        db.sql("INSERT INTO charge_settings (org_id, require_buyer, privacy_url) VALUES (:org, false, :url) ON CONFLICT (org_id) DO UPDATE SET privacy_url = excluded.privacy_url").bind("org", organizationId).bind("url", url).fetch().awaitRowsUpdated()
    }

    override suspend fun calendar(organizationId: UUID): CollectionCalendar? =
        db.sql("SELECT * FROM collection_calendar WHERE org_id = :org").bind("org", organizationId).map { r, _ ->
            CollectionCalendar(r.get("cutoff", LocalTime::class.java), r.bool("skip_weekends"), r.text("holidays").split(',').filter { it.isNotEmpty() }.map(LocalDate::parse).toSet())
        }.awaitOneOrNull()

    override suspend fun saveCalendar(organizationId: UUID, calendar: CollectionCalendar, by: String, at: Instant) {
        db.sql(
            """INSERT INTO collection_calendar (org_id, cutoff, skip_weekends, holidays, updated_by, updated_at) VALUES (:org, :cutoff, :weekends, :holidays, :by, :at)
               ON CONFLICT (org_id) DO UPDATE SET cutoff = excluded.cutoff, skip_weekends = excluded.skip_weekends, holidays = excluded.holidays, updated_by = excluded.updated_by, updated_at = excluded.updated_at""",
        ).bind("org", organizationId).bindOrNull("cutoff", calendar.cutoff).bind("weekends", calendar.skipWeekends).bind("holidays", calendar.holidays.sorted().joinToString(","))
            .bind("by", by).bind("at", at.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun dailyCloses(organizationId: UUID, from: LocalDate, to: LocalDate): List<DailyClose> = db.sql(
        """SELECT day, channel, sum(n)::bigint AS n, sum(gross)::bigint AS gross, sum(refunds)::bigint AS refunds, sum(refunded)::bigint AS refunded, sum(settled)::bigint AS settled, sum(net)::bigint AS net FROM (
             SELECT business_date AS day, channel, count(*) AS n, sum(amount_cents) AS gross, 0 AS refunds, 0 AS refunded, count(settled_at) AS settled, coalesce(sum(net_cents), 0) AS net
               FROM payment WHERE org_id = :org AND business_date BETWEEN :from AND :to GROUP BY 1, 2
             UNION ALL
             SELECT reversed_business_date, channel, 0, 0, count(*), sum(amount_cents), 0, 0
               FROM payment WHERE org_id = :org AND reversed_business_date BETWEEN :from AND :to GROUP BY 1, 2) x
           GROUP BY day, channel ORDER BY day DESC, channel""",
    ).bind("org", organizationId).bind("from", from).bind("to", to).map { r, _ ->
        DailyClose(r.get("day", LocalDate::class.java)!!, PaymentChannel.valueOf(r.text("channel")), r.long("n"), r.long("gross"), r.long("refunds"), r.long("refunded"), r.long("settled"), r.long("net"))
    }.flow().toList()

    override fun paymentReport(organizationId: UUID, from: LocalDate, to: LocalDate): Flow<PaymentReportRow> = db.sql(
        """SELECT o.id AS o_id, o.reference, o.public_token, o.payer_name, o.payer_email, o.concept, o.vat_percent, o.due_date, o.status AS o_status, o.created_at, o.updated_at, p.*
             FROM payment p JOIN obligation o ON o.id = p.obligation_id
            WHERE p.org_id = :org AND (p.business_date BETWEEN :from AND :to OR p.reversed_business_date BETWEEN :from AND :to) ORDER BY p.business_date, p.approved_at, p.id""",
    ).bind("org", organizationId).bind("from", from).bind("to", to).map { r, _ ->
        val o = Obligation(
            r.uuid("o_id"), organizationId, r.text("reference"), r.text("public_token"), r.text("payer_name"), r.text("payer_email"), r.text("concept"), r.long("amount_cents"),
            r.get("vat_percent", BigDecimal::class.java)!!, r.get("due_date", LocalDate::class.java), ObligationStatus.valueOf(r.text("o_status")), r.instant("created_at"), r.instant("updated_at"),
        )
        PaymentReportRow(r.payment(), o, r.get("reversed_business_date", LocalDate::class.java))
    }.flow()

    private fun Readable.obligation() = Obligation(
        uuid("id"), uuid("org_id"), text("reference"), text("public_token"), text("payer_name"), text("payer_email"), text("concept"), long("amount_cents"),
        get("vat_percent", BigDecimal::class.java)!!, get("due_date", LocalDate::class.java), ObligationStatus.valueOf(text("status")), instant("created_at"), instant("updated_at"),
        textOrNull("buyer_id_type")?.let { Buyer(BuyerIdType.valueOf(it), text("buyer_id"), text("buyer_name"), textOrNull("buyer_address")) },
        textOrNull("return_url"),
    )

    private fun Readable.incident() = Incident(
        uuid("id"), uuid("org_id"), IncidentKind.valueOf(text("kind")), text("provider_tx"), get("obligation_id", UUID::class.java), text("detail"),
        instant("created_at"), instantOrNull("resolved_at"), textOrNull("resolved_by"), textOrNull("resolution"),
    )

    private fun Readable.link() = PaymentLink(uuid("id"), uuid("org_id"), uuid("obligation_id"), textOrNull("url"), text("status") == "OPEN", instant("created_at"), instant("expires_at"), get("account_id", UUID::class.java))

    private fun Readable.payment() = Payment(
        uuid("id"), uuid("org_id"), uuid("obligation_id"), get("link_id", UUID::class.java), text("provider_tx"), textOrNull("authorization_code"), long("amount_cents"), bool("excess"),
        PaymentStatus.valueOf(text("status")), instant("approved_at"), instantOrNull("reversed_at"), instantOrNull("settled_at"), longOrNull("net_cents"),
        get("business_date", LocalDate::class.java)!!, PaymentChannel.valueOf(text("channel")), textOrNull("recorded_by"), instantOrNull("refund_requested_at"),
    )

    private companion object {
        const val ZONE = "America/Guayaquil"
        const val ROWS = "SELECT o.*"
    }
}
