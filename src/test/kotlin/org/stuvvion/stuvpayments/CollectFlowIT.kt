package org.stuvvion.stuvpayments

import kotlinx.coroutines.runBlocking
import java.time.Duration
import java.net.URLEncoder
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.stuvvion.stuvpayments.collections.adapter.nuvei.NuveiAuth
import org.stuvvion.stuvpayments.support.TestDatabase
import reactor.core.publisher.Mono
import reactor.netty.http.server.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** El servicio completo por HTTP, con seguridad real y PostgreSQL real. Nuvei es un servidor local que imita su contrato publicado. */
@Tag("integration")
@SpringBootTest
class CollectFlowIT {
    @Autowired lateinit var context: ApplicationContext

    @Autowired lateinit var points: org.stuvvion.stuvpayments.points.application.PointService

    private val org: UUID = UUID.randomUUID()
    private lateinit var http: WebTestClient
    private lateinit var accountId: String

    @BeforeEach fun setUp() {
        // La liquidación de mil líneas pasa de los 5 segundos por defecto con la máquina ocupada.
        http = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).configureClient().responseTimeout(Duration.ofSeconds(30)).build()
        nuveiStatus = 200
        refundReply = 200 to """{"status":"success","detail":"Completed"}"""
        accountId = connect(org)
    }

    // ---- ayudas ----
    private fun client(of: UUID = org, role: String = "OWNER") = http.mutateWith(mockJwt().jwt { it.subject("ana").claim("org_id", of.toString()).claim("role", role) })
    private fun WebTestClient.ResponseSpec.json(): JsonNode = JSON.readTree(expectBody(String::class.java).returnResult().responseBody!!)

    private fun connect(of: UUID): String {
        val r = client(of).put().uri("/api/v1/nuvei-account").contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"displayName":"Colegio <Andes>","environment":"TEST","appCode":"APP","appKey":"$KEY"}""").exchange().expectStatus().isOk.json()
        assertFalse(r.toString().contains(KEY))
        return r["callbackUrl"].stringValue().substringAfterLast('/')
    }

    private fun request(key: String, reference: String, amount: Long = 11_500, of: UUID = org, role: String = "OWNER") = client(of, role).post().uri("/api/v1/obligations")
        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
        .bodyValue("""{"reference":"$reference","payerName":"Luz Paz","payerEmail":"luz@example.com","concept":"Pensión enero","amountCents":$amount,"vatPercent":15}""").exchange()

    private inner class Debt(amount: Long = 11_500) {
        private val json = request("key-${UUID.randomUUID()}", "R-${UUID.randomUUID()}", amount).expectStatus().isCreated.json()
        val id: String = json["id"].stringValue()
        val page: String = json["paymentUrl"].stringValue().removePrefix("https://cobros.example.com")

        fun pay() = http.post().uri(page).exchange()
        /** Pulsa "Pagar" y devuelve el dev_reference que recibió Nuvei. */
        fun open(): String { pay().expectStatus().isSeeOther; return JSON.readTree(orders.last())["order"]["dev_reference"].stringValue() }
        fun detail() = client().get().uri("/api/v1/obligations/$id").exchange().expectStatus().isOk.json()
        fun status(): String = detail()["obligation"]["status"].stringValue()
        fun html(): String = http.get().uri(page).exchange().expectStatus().isOk.expectBody(String::class.java).returnResult().responseBody!!
    }

    private fun notice(tx: String, ref: String, status: Int = 1, detail: Int = 3, amount: String = "115.00", key: String = KEY, account: String = accountId) =
        http.post().uri("/webhooks/nuvei/$account").contentType(MediaType.APPLICATION_JSON).bodyValue(
            """{"transaction":{"id":"$tx","status":"$status","status_detail":"$detail","dev_reference":"$ref","amount":"$amount","authorization_code":"A1","application_code":"APP",
               "stoken":"${NuveiAuth.stoken(tx, "APP", "u1", key)}"},"user":{"id":"u1","email":"luz@example.com"},"card":{"number":"4111"}}""",
        ).exchange().returnResult(Void::class.java).status.value()

    private fun balances(of: UUID = org): Map<String, Long> = client(of).get().uri("/api/v1/ledger/balances").exchange().expectStatus().isOk.json()
        .associate { it["account"].stringValue() to it["debit"].longValue() - it["credit"].longValue() }
    private fun incidents() = client().get().uri("/api/v1/incidents").exchange().expectStatus().isOk.json()
    private fun kinds() = incidents().toList().map { it["kind"].stringValue() }
    private fun tx() = "CI-${counter.incrementAndGet()}"
    private fun import(csv: String) = client().post().uri("/api/v1/settlements").contentType(MediaType("text", "csv")).bodyValue(csv).exchange()
    private fun sql(q: String): Long = DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { c -> c.createStatement().executeQuery(q).use { it.next(); it.getLong(1) } }

    // ---- datos de quien paga, regreso a la tienda y QR ----
    @Test fun `the owner corrects the payer of a charge`() {
        val d = Debt()
        fun correct(email: String, role: String = "OWNER") = client(role = role).put().uri("/api/v1/obligations/${d.id}/payer").contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"payerName":"Luz Paz Vera","payerEmail":"$email"}""").exchange()
        correct("luz.vera@example.com", "MEMBER").expectStatus().isForbidden
        correct("no-es-correo").expectStatus().isBadRequest
        correct("luz.vera@example.com").expectStatus().isOk
        assertEquals("luz.vera@example.com", d.detail()["obligation"]["payerEmail"].stringValue())
        assertEquals("Luz Paz Vera", d.detail()["obligation"]["payerName"].stringValue())
    }

    @Test fun `the payer page links back to the shop`() {
        fun charge(url: String) = client().post().uri("/api/v1/obligations").header("Idempotency-Key", "key-${UUID.randomUUID()}").contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"reference":"W-${UUID.randomUUID()}","payerName":"Luz","payerEmail":"luz@example.com","concept":"Pedido","amountCents":100,"vatPercent":15,"returnUrl":"$url"}""").exchange()
        charge("http://tienda.example.com/gracias").expectStatus().isBadRequest
        val page = charge("https://tienda.example.com/gracias?pedido=1&x=2").expectStatus().isCreated.json()["paymentUrl"].stringValue().removePrefix("https://cobros.example.com")
        val html = http.get().uri(page).exchange().expectBody(String::class.java).returnResult().responseBody!!
        assertTrue(html.contains("""href="https://tienda.example.com/gracias?pedido=1&amp;x=2""""))
    }

    private fun point(code: String, amount: Long? = null, role: String = "OWNER", of: UUID = org) = client(of, role).post().uri("/api/v1/collection-points").contentType(MediaType.APPLICATION_JSON)
        .bodyValue("""{"code":"$code","name":"Caja <1>","branch":"Matriz","register":"","concept":"Consumo","amountCents":$amount,"vatPercent":15}""").exchange()

    private fun scan(path: String, fields: Map<String, String>) = http.post().uri(path).contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .bodyValue(fields.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, Charsets.UTF_8)}" }).exchange()

    private fun form(path: String): String = http.get().uri(path).exchange().expectStatus().isOk.expectBody(String::class.java).returnResult().responseBody!!
    private fun nonce(html: String) = Regex("name=\"nonce\" value=\"([^\"]+)\"").find(html)!!.groupValues[1]

    @Test fun `scanning a fixed QR creates one charge and leads to its payment page`() {
        point("caja1", role = "MEMBER").expectStatus().isForbidden
        val created = point("caja1").expectStatus().isCreated.json()
        point("CAJA1").expectStatus().isEqualTo(409)
        assertEquals(0, client(UUID.randomUUID()).get().uri("/api/v1/collection-points").exchange().json().size())
        val path = created["url"].stringValue().removePrefix("https://cobros.example.com")
        val html = form(path)
        assertTrue(html.contains("Caja &lt;1&gt;"))
        val fields = mapOf("nonce" to nonce(html), "amount" to "12,50", "payerName" to "Ana", "payerEmail" to "ana@example.com", "concept" to "", "idType" to "CEDULA", "idNumber" to "")
        scan(path, fields + ("amount" to "doce")).expectStatus().isBadRequest
        scan(path, fields + ("idNumber" to "123")).expectStatus().isBadRequest
        val page = scan(path, fields).expectStatus().isSeeOther.returnResult(Void::class.java).responseHeaders.location!!.toString()
        assertEquals(page, scan(path, fields).expectStatus().isSeeOther.returnResult(Void::class.java).responseHeaders.location!!.toString())
        val all = client().get().uri("/api/v1/obligations").exchange().json()
        assertEquals(1, all.size())
        assertEquals(1_250L, all[0]["amountCents"].longValue())
        assertEquals("Consumo", all[0]["concept"].stringValue())
        assertTrue(all[0]["reference"].stringValue().startsWith("CAJA1-"))
        assertTrue(form(page).contains("12.50"))
    }

    @Test fun `a fixed amount cannot be changed by the payer and an inactive point is gone`() {
        val created = point("fijo", 500).expectStatus().isCreated.json()
        val path = created["url"].stringValue().removePrefix("https://cobros.example.com")
        scan(path, mapOf("nonce" to nonce(form(path)), "amount" to "0.01", "payerName" to "Ana", "payerEmail" to "ana@example.com")).expectStatus().isSeeOther
        assertEquals(500L, client().get().uri("/api/v1/obligations").exchange().json()[0]["amountCents"].longValue())
        client().put().uri("/api/v1/collection-points/${created["id"].stringValue()}").contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"name":"Caja","concept":"Consumo","vatPercent":15,"active":false}""").exchange().expectStatus().isOk
        http.get().uri(path).exchange().expectStatus().isNotFound
    }

    @Test fun `QR charges nobody paid are cancelled after a day`() {
        val path = point("limpieza", 500).expectStatus().isCreated.json()["url"].stringValue().removePrefix("https://cobros.example.com")
        fun create() = scan(path, mapOf("nonce" to nonce(form(path)), "payerName" to "Ana", "payerEmail" to "ana@example.com")).expectStatus().isSeeOther
        create()
        runBlocking { points.closeUnpaid() }
        assertEquals(500L, balances()["PAYER_RECEIVABLE"])
        sql("WITH u AS (UPDATE point_charge SET created_at = created_at - interval '25 hours' WHERE org_id = '$org' RETURNING 1) SELECT count(*) FROM u")
        runBlocking { points.closeUnpaid() }
        assertEquals("CANCELLED", client().get().uri("/api/v1/obligations").exchange().json()[0]["status"].stringValue())
        assertEquals(0L, balances()["PAYER_RECEIVABLE"])
    }

    // ---- deudas ----
    @Test fun `repeating a request returns the same debt and different data is refused`() {
        val first = request("clave-0001", "A").expectStatus().isCreated.json()
        assertEquals(first["id"], request("clave-0001", "A").expectStatus().isCreated.json()["id"])
        request("clave-0001", "A", 999).expectStatus().isEqualTo(409)
        request("clave-0002", "A").expectStatus().isEqualTo(409)
        assertEquals(1, client().get().uri("/api/v1/obligations").exchange().json().size())
        assertEquals(11_500L, balances()["PAYER_RECEIVABLE"])
    }

    @Test fun `another organization cannot see or cancel a debt and a member cannot administer`() {
        val d = Debt()
        val other = UUID.randomUUID()
        client(other).get().uri("/api/v1/obligations/${d.id}").exchange().expectStatus().isNotFound
        client(other).post().uri("/api/v1/obligations/${d.id}/cancel").exchange().expectStatus().isNotFound
        assertEquals(0, client(other).get().uri("/api/v1/obligations").exchange().json().size())
        request("clave-0003", "B", role = "MEMBER").expectStatus().isCreated
        client(role = "MEMBER").post().uri("/api/v1/obligations/${d.id}/cancel").exchange().expectStatus().isForbidden
        client(role = "MEMBER").get().uri("/api/v1/nuvei-account").exchange().expectStatus().isForbidden
        http.get().uri("/api/v1/obligations").exchange().expectStatus().isUnauthorized
        assertEquals("PENDING", d.status())
    }

    @Test fun `the list is paged from newest to oldest`() {
        val ids = List(5) { Debt().id }.reversed()
        val first = client().get().uri("/api/v1/obligations?limit=2").exchange().json().toList().map { it["id"].stringValue() }
        val rest = client().get().uri("/api/v1/obligations?limit=10&before=${first.last()}").exchange().json().toList().map { it["id"].stringValue() }
        assertEquals(ids, first + rest)
    }

    // ---- página de pago ----
    @Test fun `opening the page has no effect and paying reuses one link`() {
        val d = Debt()
        val before = orders.size
        val html = d.html()
        assertTrue(html.contains("115.00") && html.contains("Colegio &lt;Andes&gt;") && !html.contains("luz@example.com"))
        assertEquals(before, orders.size)
        val pool = Executors.newFixedThreadPool(8)
        val codes = List(8) { pool.submit<Int> { d.pay().returnResult(Void::class.java).status.value() } }.map { it.get() }
        pool.shutdown()
        assertTrue(303 in codes && codes.all { it == 303 || it == 409 }, codes.toString())
        d.open()
        assertEquals(before + 1, orders.size)
        val order = JSON.readTree(orders.last())
        assertEquals("115.00|100.00|15.00|15", listOf("amount", "taxable_amount", "vat", "tax_percentage").joinToString("|") { k -> Regex("\"$k\":([0-9.]+)").find(orders.last())!!.groupValues[1] })
        assertFalse(order["configuration"]["partial_payment"].booleanValue())
        http.get().uri("/p/no-existe").exchange().expectStatus().isNotFound
    }

    @Test fun `if Nuvei fails the payer can try again`() {
        val d = Debt()
        nuveiStatus = 500
        d.pay().expectStatus().isEqualTo(502)
        nuveiStatus = 200
        d.pay().expectStatus().isSeeOther
    }

    @Test fun `an expired link is replaced only after a grace period`() {
        val d = Debt()
        val first = d.open()
        fun age(minutes: Int) = DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { it.createStatement().executeUpdate("UPDATE payment_link SET expires_at = now() - interval '$minutes minutes' WHERE id = '$first'") }
        age(5); d.pay().expectStatus().isEqualTo(409)
        age(11); assertNotEquals(first, d.open())
        // Un pago hecho en el enlace antiguo sigue contando.
        assertEquals(200, notice(tx(), first))
        assertEquals("PAID", d.status())
    }

    // ---- avisos ----
    @Test fun `ten simultaneous copies of a notice are one payment`() {
        val d = Debt(); val ref = d.open(); val t = tx()
        val pool = Executors.newFixedThreadPool(10)
        val codes = List(10) { pool.submit<Int> { notice(t, ref) } }.map { it.get() }
        pool.shutdown()
        assertEquals(List(10) { 200 }, codes)
        assertEquals(1, d.detail()["payments"].size())
        assertEquals("PAID", d.status())
        assertTrue(d.html().contains("Pago recibido"))
        assertEquals(mapOf("CLIENT_INCOME" to -11_500L, "PAYER_RECEIVABLE" to 0L, "PROVIDER_RECEIVABLE" to 11_500L), balances())
        d.pay().expectStatus().isEqualTo(409)
    }

    @Test fun `a forged notice or one for another account changes nothing`() {
        val d = Debt(); val ref = d.open()
        assertEquals(203, notice(tx(), ref, key = "otra"))
        assertEquals(203, notice(tx(), ref, account = UUID.randomUUID().toString()))
        // Otra organización con las mismas credenciales tampoco puede pagar una deuda ajena.
        assertEquals(200, notice(tx(), ref, account = connect(UUID.randomUUID())))
        http.post().uri("/webhooks/nuvei/$accountId").contentType(MediaType.APPLICATION_JSON).bodyValue("{basura").exchange().expectStatus().isEqualTo(203)
        assertEquals("PENDING", d.status())
    }

    @Test fun `a different amount or a rejected card does not pay the debt`() {
        val d = Debt(); val ref = d.open()
        assertEquals(200, notice(tx(), ref, status = 4, detail = 9))
        assertEquals(emptyList<String>(), kinds())
        assertEquals(200, notice(tx(), ref, amount = "1.00"))
        assertEquals("PENDING", d.status())
        assertEquals(listOf("AMOUNT_MISMATCH"), kinds())
    }

    @Test fun `a second payment is kept apart to be refunded`() {
        val d = Debt(); val ref = d.open(); val extra = tx()
        notice(tx(), ref); notice(extra, ref); notice(extra, ref)
        assertEquals(listOf("EXCESS_PAYMENT"), kinds())
        assertEquals(-11_500L, balances()["PAYER_CREDIT"])
        notice(extra, ref, status = 2, detail = 7)
        assertEquals("PAID", d.status())
        assertEquals(0L, balances()["PAYER_CREDIT"])
        val id = incidents()[0]["id"].stringValue()
        fun resolve(of: UUID) = client(of).post().uri("/api/v1/incidents/$id/resolve").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"resolution":"Reembolsado en Nuvei"}""").exchange()
        resolve(UUID.randomUUID()).expectStatus().isNotFound
        resolve(org).expectStatus().isNoContent
        assertEquals(0, incidents().size())
    }

    @Test fun `a refund is recorded once, also if it arrives before the approval`() {
        val d = Debt(); val ref = d.open(); val t = tx()
        notice(t, ref); notice(t, ref, status = 2, detail = 7); notice(t, ref, status = 2, detail = 7); notice(t, ref)
        assertEquals("REFUNDED", d.status())
        assertEquals(mapOf("CLIENT_INCOME" to -11_500L, "PAYER_RECEIVABLE" to 0L, "PROVIDER_RECEIVABLE" to 0L, "REFUNDS" to 11_500L), balances())
        val e = Debt(); val r = e.open(); val u = tx()
        notice(u, r, status = 2, detail = 29); notice(u, r)
        assertEquals("PENDING", e.status())
    }

    @Test fun `a cancelled debt cannot be paid and a late payment is flagged`() {
        val d = Debt(); val ref = d.open()
        repeat(2) { client().post().uri("/api/v1/obligations/${d.id}/cancel").exchange().expectStatus().isOk }
        assertEquals(0L, balances()["PAYER_RECEIVABLE"])
        d.pay().expectStatus().isEqualTo(409)
        notice(tx(), ref)
        assertEquals("CANCELLED", d.status())
        assertEquals(listOf("EXCESS_PAYMENT"), kinds())
    }

    @Test fun `a dispute and a partial refund go to review`() {
        val d = Debt(); val ref = d.open(); val t = tx()
        notice(t, ref); notice(t, ref, status = 1, detail = 34); notice(t, ref, status = 1, detail = 4)
        assertEquals(setOf("PARTIAL_REFUND", "DISPUTE"), kinds().toSet())
        assertEquals("PAID", d.status())
    }

    // ---- conciliación ----
    @Test fun `a settlement file is matched line by line`() {
        val a = tx(); val b = tx(); val c = tx()
        notice(a, Debt().open()); notice(b, Debt().open())
        Debt().open().let { notice(c, it); notice(c, it, status = 2, detail = 7) }
        val csv = "transaccion,bruto,neto,fecha\n$a,115.00,110.40,2026-12-23\n$a,115.00,110.40,2026-12-23\n$b,100.00,96.00,2026-12-23\n$c,115.00,110.40,2026-12-23\nCI-ajena,5,5,2026-12-23\n"
        val r = import(csv).expectStatus().isCreated.json()
        assertEquals(1, r["totals"]["MATCHED"].intValue())
        assertEquals(listOf("ALREADY_SETTLED", "AMOUNT_MISMATCH", "PAYMENT_REVERSED", "UNKNOWN_PAYMENT"), r["differences"].toList().map { it["result"].stringValue() })
        assertEquals(setOf("SETTLEMENT_MISMATCH", "SETTLEMENT_OF_REVERSED"), kinds().toSet())
        assertEquals(11_040L, balances()["CLIENT_BANK"]); assertEquals(460L, balances()["PROVIDER_DEDUCTIONS"]); assertEquals(11_500L, balances()["PROVIDER_RECEIVABLE"])
        assertEquals(listOf(b), client().get().uri("/api/v1/payments/unsettled").exchange().json().toList().map { it["providerTransaction"].stringValue() })
        import(csv).expectStatus().isEqualTo(409)
        import(csv + "x,1").expectStatus().isBadRequest
    }

    @Test fun `a thousand line settlement balances`() {
        DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { c ->
            c.createStatement().execute(
                """WITH n AS (SELECT gen_random_uuid() o, gen_random_uuid() l, i FROM generate_series(1, 1000) i),
                   a AS (INSERT INTO obligation SELECT o, '$org', 'M' || i, o::text, o::text, '', 'x', 'x@x.ec', 'x', 1000 + i, 0, NULL, 'PAID', now(), now() FROM n),
                   b AS (INSERT INTO payment_link SELECT l, '$org', o, 'https://x', 'CLOSED', now(), now() FROM n)
                   INSERT INTO payment (id, org_id, obligation_id, link_id, provider_tx, amount_cents, excess, status, approved_at, business_date) SELECT o, '$org', o, l, 'M-' || i, 1000 + i, false, 'APPROVED', now(), current_date FROM n""",
            )
        }
        val rows = (1..1000).joinToString("\n") { "M-$it,${"%d.%02d".format((1000 + it) / 100, (1000 + it) % 100)},9.00,2026-12-23" }
        assertEquals(1000, import("transaccion,bruto,neto,fecha\n$rows").expectStatus().isCreated.json()["totals"]["MATCHED"].intValue())
        val total = (1..1000).sumOf { 1000L + it }
        assertEquals(mapOf("CLIENT_BANK" to 900_000L, "PROVIDER_DEDUCTIONS" to total - 900_000, "PROVIDER_RECEIVABLE" to -total), balances())
    }

    @Test fun `the summary adds up in the database`() {
        Debt(); Debt(500)
        notice(tx(), Debt().open())
        val s = client().get().uri("/api/v1/summary").exchange().expectStatus().isOk.json()
        assertEquals(listOf(2L, 12_000L, 0L, 1L, 11_500L, 0L), listOf("pendingCount", "pendingCents", "overdueCount", "unsettledCount", "unsettledCents", "openIncidents").map { s[it].longValue() })
    }

    // ---- horario de acceso ----
    private fun schedule(windows: String, user: String? = null, role: String = "OWNER") = client(role = role).put().uri("/api/v1/access/schedules").contentType(MediaType.APPLICATION_JSON)
        .bodyValue("""{"userId":${user?.let { "\"$it\"" }},"windows":$windows}""").exchange()

    @Test fun `members only get in during their hours and the owner is never locked out`() {
        val always = (1..7).joinToString(",", "[", "]") { """{"day":$it,"from":"00:00","to":"23:59"}""" }
        fun list(role: String) = client(role = role).get().uri("/api/v1/obligations").exchange().returnResult(Void::class.java).status.value()
        assertEquals(200, list("MEMBER"))
        schedule("[]").expectStatus().isOk
        assertEquals(403, list("MEMBER")); assertEquals(200, list("OWNER"))
        val mine = client(role = "MEMBER").get().uri("/api/v1/access/me").exchange().expectStatus().isOk.json()
        assertFalse(mine["allowedNow"].booleanValue())
        schedule(always, "otra").expectStatus().isOk; assertEquals(403, list("MEMBER"))
        schedule(always, "ana").expectStatus().isOk; assertEquals(200, list("MEMBER"))
        schedule(always, "ana", "MEMBER").expectStatus().isForbidden
        schedule("""[{"day":1,"from":"18:00","to":"08:00"}]""").expectStatus().isBadRequest
        client().delete().uri("/api/v1/access/schedules?userId=ana").exchange().expectStatus().isNoContent; assertEquals(403, list("MEMBER"))
        client().delete().uri("/api/v1/access/schedules").exchange().expectStatus().isNoContent; assertEquals(200, list("MEMBER"))
        assertEquals(1, client().get().uri("/api/v1/access/schedules").exchange().json().size())
    }

    // ---- reembolsos ----
    private fun payment(d: Debt) = d.detail()["payments"][0]
    private fun refund(d: Debt, role: String = "OWNER") = client(role = role).post().uri("/api/v1/payments/${payment(d)["id"].stringValue()}/refund").exchange()

    @Test fun `a refund is asked once and also accepts the later notice`() {
        val d = Debt(); val ref = d.open(); val t = tx(); notice(t, ref)
        val before = refundsAsked.size
        refund(d, "MEMBER").expectStatus().isForbidden
        assertEquals("REVERSED", refund(d).expectStatus().isOk.json()["status"].stringValue())
        assertEquals("REFUNDED", d.status())
        assertEquals(before + 1, refundsAsked.size)
        assertEquals(t, JSON.readTree(refundsAsked.last())["transaction"]["id"].stringValue())
        assertEquals(200, notice(t, ref, status = 2, detail = 7))
        assertEquals(11_500L, balances()["REFUNDS"])
        refund(d).expectStatus().isEqualTo(409)
        client(UUID.randomUUID()).post().uri("/api/v1/payments/${payment(d)["id"].stringValue()}/refund").exchange().expectStatus().isNotFound
    }

    @Test fun `a refund is only final when Nuvei says so`() {
        val d = Debt(); val ref = d.open(); val t = tx(); notice(t, ref)
        refundReply = 200 to """{"status":"failure","detail":"x"}"""
        refund(d).expectStatus().isEqualTo(409)
        refundReply = 400 to """{"error":{"type":"x"}}"""
        refund(d).expectStatus().isEqualTo(409)
        refundReply = 200 to """{"status":"pending","detail":"Waiting gateway confirmation"}"""
        assertEquals("APPROVED", refund(d).expectStatus().isOk.json()["status"].stringValue())
        assertEquals("PAID", d.status())
        refund(d).expectStatus().isEqualTo(409)
        notice(t, ref, status = 2, detail = 7)
        assertEquals("REFUNDED", d.status())
        // Sin respuesta clara no se repite enseguida: pudo haberse hecho.
        val e = Debt(); notice(tx(), e.open())
        refundReply = 503 to "{}"
        refund(e).expectStatus().isEqualTo(502)
        assertEquals("PAID", e.status())
        refund(e).expectStatus().isEqualTo(409)
    }

    // ---- pagos en caja ----
    private fun cashier(on: Boolean) = client().put().uri("/api/v1/access/cashiers/ana").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"allowed":$on}""").exchange().expectStatus().isNoContent
    private fun direct(d: Debt, body: String = """{"channel":"CASH","amountCents":11500,"receipt":"R-77"}""") =
        client(role = "MEMBER").post().uri("/api/v1/obligations/${d.id}/payments").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()

    @Test fun `a cash payment is recorded once and never waits for Nuvei`() {
        cashier(true); val d = Debt(); val ref = d.open()
        direct(d, """{"channel":"CASH","amountCents":1}""").expectStatus().isBadRequest
        direct(d, """{"channel":"CARD","amountCents":11500}""").expectStatus().isBadRequest
        val pool = Executors.newFixedThreadPool(5)
        val codes = List(5) { pool.submit<Int> { direct(d).returnResult(Void::class.java).status.value() } }.map { it.get() }
        pool.shutdown()
        assertEquals(listOf(201, 409, 409, 409, 409), codes.sorted())
        assertEquals("ana", payment(d)["recordedBy"].stringValue())
        assertTrue(d.html().contains("R-77"))
        assertEquals(mapOf("CLIENT_DIRECT" to 11_500L, "CLIENT_INCOME" to -11_500L, "PAYER_RECEIVABLE" to 0L), balances())
        assertEquals(0, client().get().uri("/api/v1/payments/unsettled").exchange().json().size())
        // Quien ya estaba pagando con tarjeta: queda aparte para devolverlo.
        notice(tx(), ref); assertEquals(listOf("EXCESS_PAYMENT"), kinds())
        val asked = refundsAsked.size
        val cash = d.detail()["payments"].toList().first { it["channel"].stringValue() == "CASH" }["id"].stringValue()
        client().post().uri("/api/v1/payments/$cash/refund").exchange().expectStatus().isOk
        assertEquals("REFUNDED", d.status()); assertEquals(0L, balances()["CLIENT_DIRECT"]); assertEquals(asked, refundsAsked.size)
    }

    @Test fun `an operator records payments only if the owner authorized it`() {
        val d = Debt()
        assertEquals("not_cashier", direct(d).expectStatus().isForbidden.json()["code"].stringValue())
        assertFalse(client(role = "MEMBER").get().uri("/api/v1/access/me").exchange().json()["canRecordPayments"].booleanValue())
        client(role = "MEMBER").put().uri("/api/v1/access/cashiers/ana").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"allowed":true}""").exchange().expectStatus().isForbidden
        cashier(true); assertEquals("ana", client().get().uri("/api/v1/access/cashiers").exchange().json()[0].stringValue())
        direct(d).expectStatus().isCreated
        cashier(false); direct(Debt()).expectStatus().isForbidden
    }

    // ---- control ----
    @Test fun `the calendar decides the accounting day and the reports add up`() {
        val body = """{"cutoff":"00:00","skipWeekends":false,"holidays":[]}"""
        fun save(role: String) = client(role = role).put().uri("/api/v1/collection-calendar").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
        cashier(true); direct(Debt()).expectStatus().isCreated
        save("MEMBER").expectStatus().isForbidden; save("OWNER").expectStatus().isOk
        val today = java.time.LocalDate.now(java.time.ZoneId.of("America/Guayaquil")); val next = today.plusDays(1)
        val card = Debt(); notice(tx(), card.open()); refund(card).expectStatus().isOk
        val days = client(role = "MEMBER").get().uri("/api/v1/reports/daily?from=$today&to=$next").exchange().expectStatus().isOk.json().toList()
        assertEquals(listOf("$next CARD 11500 11500 0", "$today CASH 11500 0 11500"),
            days.map { "${it["day"].stringValue()} ${it["channel"].stringValue()} ${it["grossCents"]} ${it["refundCents"]} ${it["netCents"]}" })
        val csv = client().get().uri("/api/v1/reports/payments.csv?from=$today&to=$next").exchange().expectStatus().isOk.expectBody(String::class.java).returnResult().responseBody!!
        assertEquals(4, csv.split("\r\n").size) // cabecera, dos pagos y el final
        assertTrue(csv.contains("Efectivo") && csv.contains("115,00") && csv.contains("Pensión enero"))
        client().get().uri("/api/v1/reports/daily.csv?from=$today&to=$next").exchange().expectStatus().isOk
        client().get().uri("/api/v1/reports/daily?from=$next&to=$today").exchange().expectStatus().isBadRequest
    }

    @Test fun `every change is logged with who, where and the result, and cannot be edited`() {
        val d = Debt()
        client(role = "MEMBER").post().uri("/api/v1/obligations/${d.id}/cancel").header("X-Forwarded-For", "200.1.2.3").exchange().expectStatus().isForbidden
        schedule("[]").expectStatus().isOk
        client(role = "MEMBER").post().uri("/api/v1/obligations/${d.id}/cancel").exchange().expectStatus().isForbidden
        val log = client().get().uri("/api/v1/audit").exchange().expectStatus().isOk.json().toList()
        assertEquals(listOf("POST /api/v1/obligations/{id}/cancel 403", "PUT /api/v1/access/schedules 200", "POST /api/v1/obligations/{id}/cancel 403", "POST /api/v1/obligations 201", "PUT /api/v1/nuvei-account 200"),
            log.map { "${it["action"].stringValue()} ${it["status"]}" })
        assertEquals("ana", log[0]["actor"].stringValue()); assertTrue(log[0]["target"].stringValue().contains(d.id))
        assertEquals(0, client(UUID.randomUUID()).get().uri("/api/v1/audit").exchange().json().size())
        client().get().uri("/api/v1/reports/audit.csv?from=2026-01-01&to=2026-12-31").exchange().expectStatus().isOk
        DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { c ->
            for (q in listOf("UPDATE audit_event SET actor = 'x'", "DELETE FROM audit_event", "TRUNCATE audit_event")) assertFailsWith<java.sql.SQLException>(q) { c.createStatement().execute(q) }
        }
    }

    @Test fun `a read-only person sees everything and changes nothing`() {
        fun set(on: Boolean, role: String = "OWNER") = client(role = role).put().uri("/api/v1/access/read-only/ana").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"readOnly":$on}""").exchange()
        client(role = "MEMBER").get().uri("/api/v1/audit").exchange().expectStatus().isForbidden
        set(true, "MEMBER").expectStatus().isForbidden
        set(true).expectStatus().isNoContent
        assertEquals("read_only", request("clave-0009", "RO", role = "MEMBER").expectStatus().isForbidden.json()["code"].stringValue())
        client(role = "MEMBER").get().uri("/api/v1/obligations").exchange().expectStatus().isOk
        client(role = "MEMBER").get().uri("/api/v1/audit").exchange().expectStatus().isOk
        assertTrue(client(role = "MEMBER").get().uri("/api/v1/access/me").exchange().json()["readOnly"].booleanValue())
        assertEquals("ana", client().get().uri("/api/v1/access/read-only").exchange().json()[0].stringValue())
        set(false).expectStatus().isNoContent
        request("clave-0009", "RO", role = "MEMBER").expectStatus().isCreated
    }

    // ---- claves de API ----
    @Test fun `another system can only charge and read with its key until it is revoked`() {
        fun create(role: String, payments: Boolean = true) = client(role = role).post().uri("/api/v1/api-keys").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"name":"Sistema municipal","canRecordPayments":$payments}""").exchange()
        create("MEMBER").expectStatus().isForbidden
        val key = create("OWNER").expectStatus().isCreated.json()
        val secret = key["secret"].stringValue()
        schedule("[]").expectStatus().isOk // el horario es para personas
        fun call(method: HttpMethod, uri: String, body: String? = null, with: String = secret) =
            http.method(method).uri(uri).header("X-Api-Key", with).header("Idempotency-Key", "api-$uri").contentType(MediaType.APPLICATION_JSON).also { if (body != null) it.bodyValue(body) }.exchange()
        val get = HttpMethod.GET; val post = HttpMethod.POST
        val debt = call(post, "/api/v1/obligations", """{"reference":"PREDIO-1","payerName":"Luz","payerEmail":"l@x.ec","concept":"Predio","amountCents":500,"vatPercent":0}""").expectStatus().isCreated.json()
        assertEquals(debt["id"], call(get, "/api/v1/obligations?reference=PREDIO-1").expectStatus().isOk.json()[0]["id"])
        val payment = """{"channel":"OTHER","amountCents":500}"""
        call(post, "/api/v1/obligations/${debt["id"].stringValue()}/payments", payment, create("OWNER", false).json()["secret"].stringValue()).expectStatus().isForbidden
        call(post, "/api/v1/obligations/${debt["id"].stringValue()}/payments", payment).expectStatus().isCreated
        for (u in listOf("/api/v1/audit", "/api/v1/claims", "/api/v1/reports/claims.csv?from=2026-12-01&to=2026-12-31", "/api/v1/nuvei-account", "/api/v1/api-keys", "/api/v1/ai/tokens")) call(get, u).expectStatus().isForbidden
        call(post, "/api/v1/obligations/${debt["id"].stringValue()}/cancel").expectStatus().isForbidden
        call(get, "/api/v1/obligations", with = "stpv_no").expectStatus().isUnauthorized
        assertEquals("API: Sistema municipal", client().get().uri("/api/v1/audit").exchange().json()[0]["actor"].stringValue())
        val all = client().get().uri("/api/v1/api-keys").exchange().expectStatus().isOk.json()
        assertFalse(all.toString().contains(secret))
        client().delete().uri("/api/v1/api-keys/${key["id"].stringValue()}").exchange().expectStatus().isNoContent
        call(get, "/api/v1/obligations").expectStatus().isUnauthorized
        assertEquals(0L, sql("SELECT count(*) FROM api_key WHERE key_hash = '$secret'"))
    }

    // ---- firma ----
    @Test fun `a signature keeps the exact text and cannot be changed`() {
        val d = Debt()
        val text = client().get().uri("/api/v1/obligations/${d.id}/signatures/statement").exchange().expectStatus().isOk.json()["statement"].stringValue()
        assertTrue(text.contains("115.00") && text.contains("Pensión enero"))
        val png = java.util.Base64.getEncoder().encodeToString(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2))
        fun sign(statement: String, image: String = png, of: UUID = org) = client(of, "MEMBER").post().uri("/api/v1/obligations/${d.id}/signatures").contentType(MediaType.APPLICATION_JSON)
            .bodyValue(JSON.writeValueAsString(mapOf("signerName" to "Luz Paz", "signerDocument" to "0912345678", "statement" to statement, "image" to image))).exchange()
        assertEquals(64, sign(text).expectStatus().isCreated.json()["evidenceHash"].stringValue().length)
        sign("otro texto").expectStatus().isEqualTo(409)
        sign(text, "AAAA").expectStatus().isBadRequest
        sign(text, of = UUID.randomUUID()).expectStatus().isNotFound
        assertEquals(png, client().get().uri("/api/v1/obligations/${d.id}/signatures").exchange().json()[0]["image"].stringValue())
        DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { c -> assertFailsWith<java.sql.SQLException> { c.createStatement().execute("UPDATE signature SET signer_name = 'x'") } }
    }

    // ---- base de datos ----
    @Test fun `the database refuses unbalanced or edited ledger entries`() {
        Debt()
        DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { c ->
            for (q in listOf(
                "UPDATE ledger_line SET debit = debit + 1 WHERE debit > 0", "DELETE FROM ledger_line",
                "INSERT INTO ledger_entry VALUES (gen_random_uuid(), gen_random_uuid(), 'X', gen_random_uuid(), now())",
                "WITH e AS (SELECT id FROM ledger_entry LIMIT 1) INSERT INTO ledger_line SELECT id, 'REFUNDS', 5, 0 FROM e",
            )) assertFailsWith<java.sql.SQLException>(q) { c.createStatement().execute(q) }
        }
        assertEquals(0L, sql("SELECT count(*) FROM (SELECT entry_id FROM ledger_line GROUP BY entry_id HAVING sum(debit) <> sum(credit)) x"))
    }

    @Test fun `the application role cannot delete`() {
        DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { c ->
            assertTrue(c.createStatement().executeQuery("SELECT has_table_privilege('stuvpayments_app','payment','INSERT') AND NOT has_table_privilege('stuvpayments_app','payment','DELETE')").use { it.next(); it.getBoolean(1) })
        }
        http.get().uri("/actuator/health").exchange().expectStatus().isOk
        http.get().uri("/actuator/prometheus").exchange().expectStatus().isUnauthorized
    }

    companion object {
        private const val KEY = "clave-secreta"
        private val JSON = JsonMapper()
        private val counter = AtomicInteger()
        private val orders = CopyOnWriteArrayList<String>()
        @Volatile private var nuveiStatus = 200
        private val refundsAsked = CopyOnWriteArrayList<String>()
        @Volatile private var refundReply = 200 to ""

        private val nuvei = HttpServer.create().port(0).route { r ->
            r.post("/v2/transaction/refund/") { req, res ->
                req.receive().aggregate().asString().flatMap { body ->
                    refundsAsked += body
                    res.status(refundReply.first).sendString(Mono.just(refundReply.second)).then()
                }
            }
            r.post("/linktopay/init_order/") { req, res ->
                req.receive().aggregate().asString().flatMap { body ->
                    if (nuveiStatus == 200) orders += body
                    val reply = """{"success":true,"data":{"order":{"id":"O1"},"payment":{"payment_url":"https://link.example.com/abc"}}}"""
                    res.status(nuveiStatus).sendString(Mono.just(if (nuveiStatus == 200) reply else "{}")).then()
                }
            }
        }.bindNow()

        private val pg = TestDatabase.start().also { db ->
            DriverManager.getConnection(db.jdbcUrl, db.user, db.password).use {
                it.createStatement().execute("DO $$ BEGIN CREATE ROLE stuvpayments_app; EXCEPTION WHEN duplicate_object THEN NULL; END $$")
            }
        }

        @JvmStatic @DynamicPropertySource fun properties(registry: DynamicPropertyRegistry) {
            registry.add("DB_HOST") { pg.host }
            registry.add("DB_PORT") { pg.port }
            registry.add("DB_NAME") { pg.database }
            registry.add("DB_USER") { pg.user }
            registry.add("DB_PASSWORD") { pg.password }
            registry.add("MANAGEMENT_JWKS_URI") { "http://management.invalid/.well-known/jwks.json" }
            registry.add("PUBLIC_URL") { "https://cobros.example.com" }
            registry.add("CREDENTIALS_KEY") { "MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE=" }
            registry.add("NUVEI_REFUND_TEST_URL") { "http://localhost:${nuvei.port()}" }
            registry.add("NUVEI_TEST_URL") { "http://localhost:${nuvei.port()}" }
        }
    }
}
