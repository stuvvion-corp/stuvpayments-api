package org.stuvvion.stuvpayments

import java.sql.DriverManager
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.http.MediaType
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.util.LinkedMultiValueMap
import org.stuvvion.stuvpayments.accounts.api.GatewayAccountsApi
import org.stuvvion.stuvpayments.audit.application.AlertService
import org.stuvvion.stuvpayments.availability.adapter.R2dbcUptimeRepository
import org.stuvvion.stuvpayments.availability.application.AvailabilityService
import org.stuvvion.stuvpayments.availability.domain.Span
import org.stuvvion.stuvpayments.collections.adapter.nuvei.NuveiAuth
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.receipts.adapter.R2dbcReceiptRepository
import org.stuvvion.stuvpayments.receipts.application.ReceiptService
import org.stuvvion.stuvpayments.reminders.adapter.R2dbcReminderRepository
import org.stuvvion.stuvpayments.shared.application.MailSender
import org.stuvvion.stuvpayments.reminders.application.ReminderService
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.support.TestDatabase
import reactor.core.publisher.Mono
import reactor.netty.http.server.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Recordatorios de punta a punta. Resend es un servidor local que imita su contrato. */
@Tag("integration")
@SpringBootTest
class ReminderFlowIT {
    @Autowired lateinit var context: ApplicationContext
    @Autowired lateinit var db: DatabaseClient
    @Autowired lateinit var receivables: ReceivablesApi
    @Autowired lateinit var accounts: GatewayAccountsApi
    @Autowired lateinit var sender: MailSender
    @Autowired lateinit var tx: TransactionRunner
    @Autowired lateinit var alerts: AlertService
    private val org: UUID = UUID.randomUUID()
    private lateinit var http: WebTestClient

    @BeforeEach fun setUp() {
        http = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).build()
        client().put().uri("/api/v1/nuvei-account").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"displayName":"Colegio \"Andes\"","environment":"TEST","appCode":"APP","appKey":"k"}""").exchange().expectStatus().isOk
        status = 200; mails.clear()
    }

    private fun client(role: String = "OWNER") = http.mutateWith(mockJwt().jwt { it.subject("ana").claim("org_id", org.toString()).claim("role", role).claim("email", "ana@andes.ec") })
    private fun WebTestClient.ResponseSpec.json(): JsonNode = JSON.readTree(expectBody(String::class.java).returnResult().responseBody!!)
    private fun charge(name: String, due: LocalDate): JsonNode = client().post().uri("/api/v1/obligations").header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
        .bodyValue("""{"reference":"${UUID.randomUUID()}","payerName":"$name","payerEmail":"$name@example.com","concept":"Pensión {enlace}","amountCents":11500,"vatPercent":15,"dueDate":"$due"}""").exchange().expectStatus().isCreated.json()
    private fun rule(enabled: Boolean = true, body: String = "Hola {nombre}, debes {concepto} por {importe} desde el {vencimiento}: {enlace}", days: String = "[0,3]", role: String = "OWNER") =
        client(role).put().uri("/api/v1/reminder-rule").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"enabled":$enabled,"days":$days,"replyTo":"cobros@andes.ec","subject":"Pago a {comercio}","body":"$body"}""").exchange()
    private fun runAt(time: String) = runBlocking {
        ReminderService(R2dbcReminderRepository(db), receivables, accounts, sender, tx, Clock.fixed(Instant.parse(time), ZoneOffset.UTC), Duration.ZERO).sendDue()
    }
    private fun recipients() = mails.map { it.second["to"][0].stringValue().substringBefore('@') }.sorted()

    @Test fun `each pending charge gets one email per configured day in working hours`() {
        val eva = charge("eva", LocalDate.parse("2027-03-10"))
        charge("leo", LocalDate.parse("2027-03-07")); charge("mia", LocalDate.parse("2027-03-09"))
        val paid = charge("tom", LocalDate.parse("2027-03-10"))
        client().post().uri("/api/v1/obligations/${paid["id"].stringValue()}/cancel").exchange().expectStatus().isOk
        rule(enabled = false).expectStatus().isOk; runAt("2027-03-10T15:00:00Z"); assertEquals(emptyList(), recipients())
        rule().expectStatus().isOk
        runAt("2027-03-10T12:00:00Z") // 7:00 en Ecuador
        assertEquals(emptyList(), recipients())
        runAt("2027-03-10T15:00:00Z"); runAt("2027-03-10T15:15:00Z")
        assertEquals(listOf("eva", "leo"), recipients())

        val (_, mail) = mails.first { "eva@" in it.second.toString() }
        val url = eva["paymentUrl"].stringValue()
        assertEquals("Hola eva, debes Pensión {enlace} por US$ 115.00 desde el 10/03/2027: $url", mail["text"].stringValue())
        assertEquals("\"Colegio Andes\" <no-reply@stuvvion.example>", mail["from"].stringValue())
        assertEquals("cobros@andes.ec", mail["reply_to"].stringValue())
        assertEquals("SENT", client("MEMBER").get().uri("/api/v1/obligations/${eva["id"].stringValue()}/reminders").exchange().json()[0]["status"].stringValue())
    }

    @Test fun `a failed email is retried with the same key and then abandoned`() {
        charge("eva", LocalDate.parse("2027-03-10")); rule().expectStatus().isOk
        status = 500
        for (t in listOf("15:00", "15:05", "15:20", "15:40", "16:00", "16:20")) runAt("2027-03-10T$t:00Z")
        assertEquals(3, mails.size)
        assertEquals(1, mails.map { it.first }.distinct().size)
    }

    @Test fun `a person can send a reviewed text a few times a day`() {
        val c = charge("eva", LocalDate.parse("2027-03-10")); val id = c["id"].stringValue()
        fun send(text: String) = client("MEMBER").post().uri("/api/v1/obligations/$id/reminders").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"text":"$text"}""").exchange()
        send("corto").expectStatus().isBadRequest
        repeat(3) { send("Hola Eva, te recuerdo el pago pendiente.").expectStatus().isCreated }
        send("Hola Eva, te recuerdo el pago pendiente.").expectStatus().isEqualTo(409)
        assertEquals(3, mails.size)
        assertTrue(mails.all { it.second["text"].stringValue().endsWith(c["paymentUrl"].stringValue()) && it.second["reply_to"].stringValue() == "ana@andes.ec" })
        client().post().uri("/api/v1/obligations/$id/cancel").exchange().expectStatus().isOk
        send("Hola Eva, te recuerdo el pago pendiente.").expectStatus().isEqualTo(409)
    }

    @Test fun `the rule is validated and belongs to the owner`() {
        val first = client().get().uri("/api/v1/reminder-rule").exchange().expectStatus().isOk.json()
        assertTrue(!first["enabled"].booleanValue() && first["available"].booleanValue() && first["replyTo"].stringValue() == "ana@andes.ec")
        rule(role = "MEMBER").expectStatus().isForbidden
        rule(body = "Un texto sin dirección de pago").expectStatus().isBadRequest
        rule(body = "Hola {apellido}, paga aquí: {enlace}").expectStatus().isBadRequest
        rule(days = "[]").expectStatus().isBadRequest
        rule(days = "[400]").expectStatus().isBadRequest
    }

    private fun answer(id: String, text: String = "Ya anulamos el segundo cobro.") =
        client("MEMBER").post().uri("/api/v1/claims/$id/answer").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"text":"$text"}""").exchange()
    private fun claims(answered: Boolean) = client("MEMBER").get().uri("/api/v1/claims?answered=$answered").exchange().expectStatus().isOk.json()
    private fun submit(token: String, vararg changed: Pair<String, String>) = http.post().uri("/p/$token/reclamo").contentType(MediaType.APPLICATION_FORM_URLENCODED).bodyValue(LinkedMultiValueMap<String, String>().apply {
        setAll(mapOf("kind" to "DUPLICATE", "claimant" to "Luz <b>Paz", "contact" to "luz@example.com", "happenedOn" to "2026-12-01", "description" to "Me cobraron dos veces <script>", "request" to "Devuélvanme uno") + changed)
    }).exchange()

    @Test fun `the payer files a claim from the payment page and reads the answer there and by email`() {
        client().put().uri("/api/v1/claim-settings").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"responseDays":3}""").exchange().expectStatus().isOk
        client("MEMBER").put().uri("/api/v1/claim-settings").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"responseDays":30}""").exchange().expectStatus().isForbidden
        val charge = charge("eva", LocalDate.parse("2027-03-10")); val token = charge["paymentUrl"].stringValue().substringAfter("/p/")
        fun page() = http.get().uri("/p/$token/reclamo").exchange().expectStatus().isOk.expectBody(String::class.java).returnResult().responseBody!!
        assertTrue("/p/$token/reclamo" in http.get().uri("/p/$token").exchange().expectBody(String::class.java).returnResult().responseBody!!); assertTrue("Enviar reclamo" in page())
        submit(token, "happenedOn" to "2099-01-01").expectStatus().isBadRequest
        val refused = submit(token, "description" to "<i>no").expectStatus().isBadRequest.expectBody(String::class.java).returnResult().responseBody!!
        assertTrue("&lt;i&gt;no" in refused && "luz@example.com" in refused) // lo escrito no se pierde
        val receipt = submit(token).expectStatus().isCreated.expectBody(String::class.java).returnResult().responseBody!!
        assertTrue("Tu número es R-000001" in receipt)

        val claim = claims(false).single()
        assertEquals("${charge["id"].stringValue()} true false", "${claim["obligationId"].stringValue()} ${claim["fromPayer"].booleanValue()} ${claim["overdue"].booleanValue()}")
        assertEquals(LocalDate.now(ZoneId.of("America/Guayaquil")).plusDays(3).toString(), claim["dueOn"].stringValue())
        assertTrue("luz@example.com" !in page() && "Luz" !in page())
        val id = claim["id"].stringValue()
        assertTrue(answer(id).expectStatus().isOk.json()["emailed"].booleanValue()); answer(id).expectStatus().isEqualTo(409)
        assertEquals("luz@example.com", mails.single().second["to"][0].stringValue()); assertTrue("R-000001" in mails.single().second["subject"].stringValue())
        assertTrue("Ya anulamos el segundo cobro." in page()); assertEquals(0, claims(false).size()); assertEquals(1, claims(true).size())
        val csv = client().get().uri("/api/v1/reports/claims.csv?from=2026-12-01&to=2027-11-30").exchange().expectStatus().isOk.expectBody(String::class.java).returnResult().responseBody!!
        assertTrue("R-000001" in csv && "Me cobraron dos veces" in csv && ";Sí;" in csv)
        http.get().uri("/p/no-existe/reclamo").exchange().expectStatus().isNotFound; http.get().uri("/p/$token/otra").exchange().expectStatus().is4xxClientError
    }

    @Test fun `claims are limited per charge, numbered per organization, measured and erasable`() {
        val charge = charge("leo", LocalDate.parse("2027-03-10")); val id = charge["id"].stringValue(); val token = charge["paymentUrl"].stringValue().substringAfter("/p/")
        repeat(3) { submit(token, "contact" to "0991234567").expectStatus().isCreated }; submit(token).expectStatus().isEqualTo(409)
        val body = """{"kind":"REFUND","claimant":"Leo Mora","contact":"leo@otro.ec","description":"Vino a la ventanilla a reclamar","happenedOn":"2026-12-01","request":"Devolución"}"""
        fun register(as_: WebTestClient) = as_.post().uri("/api/v1/obligations/$id/claims").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
        assertEquals("R-000004", register(client("MEMBER")).expectStatus().isCreated.json()["number"].stringValue())
        val stranger = http.mutateWith(mockJwt().jwt { it.subject("eve").claim("org_id", UUID.randomUUID().toString()).claim("role", "OWNER") })
        register(stranger).expectStatus().isNotFound; stranger.post().uri("/api/v1/claims/${claims(false)[0]["id"].stringValue()}/answer").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"text":"No es de mi organización"}""").exchange().expectStatus().isNotFound

        val first = claims(false)[0]["id"].stringValue()
        assertTrue(!answer(first).expectStatus().isOk.json()["emailed"].booleanValue()) // solo dejó teléfono
        DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { it.createStatement().execute("UPDATE claim SET due_on = '2026-01-01' WHERE org_id = '$org' AND number = 2") }
        val s = client().get().uri("/api/v1/claims/summary").exchange().expectStatus().isOk.json()
        assertEquals("3 1 4 1 100", listOf("open", "overdue", "received", "answered", "onTimePercent").joinToString(" ") { s[it].intValue().toString() })

        client().post().uri("/api/v1/obligations/$id/cancel").exchange().expectStatus().isOk
        fun erase() = client().post().uri("/api/v1/personal-data/erasures").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"identifier":"leo@otro.ec"}""").exchange().expectStatus().isOk.json()
        assertEquals(1, erase()["pending"].intValue()); assertEquals(3, claims(false).size()) // hay que responder antes
        claims(false).forEach { answer(it["id"].stringValue()).expectStatus().isOk }
        assertEquals(1, erase()["erased"].intValue())
        assertTrue(client().get().uri("/api/v1/obligations/$id/claims").exchange().json().toString().let { "Leo" !in it && "0991234567" !in it && "ventanilla" !in it })
    }

    @Test fun `unusual activity is reported once, by email too, and again if it doubles`() {
        client().put().uri("/api/v1/alert-settings").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"email":"no es un correo"}""").exchange().expectStatus().isBadRequest
        client().put().uri("/api/v1/alert-settings").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"email":"jefa@andes.ec"}""").exchange().expectStatus().isOk
        fun deny(times: Int) = repeat(times) { client("MEMBER").put().uri("/api/v1/alert-settings").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"email":""}""").exchange().expectStatus().isForbidden }
        fun scan() = runBlocking { alerts.scan() }
        fun list() = client().get().uri("/api/v1/alerts").exchange().expectStatus().isOk.json()
        deny(9); scan(); assertEquals(0, list().size())
        deny(1); scan(); scan()
        val alert = list().single(); assertEquals("DENIED ana@andes.ec 10", "${alert["kind"].stringValue()} ${alert["who"].stringValue()} ${alert["count"].intValue()}")
        assertEquals("jefa@andes.ec", mails.single().second["to"][0].stringValue()); assertTrue("intentó 10 veces" in mails.single().second["text"].stringValue())

        fun review(role: String) = client(role).post().uri("/api/v1/alerts/${alert["id"].stringValue()}/review").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"note":"Era una prueba"}""").exchange()
        client("MEMBER").get().uri("/api/v1/alerts").exchange().expectStatus().isForbidden; review("MEMBER").expectStatus().isForbidden // van 12
        review("OWNER").expectStatus().isNoContent; review("OWNER").expectStatus().isEqualTo(409)
        deny(7); scan(); assertTrue(!list().single()["reviewedAt"].isNull); assertEquals(1, mails.size) // 19: menos del doble
        deny(5); scan(); assertTrue(list().single()["reviewedAt"].isNull); assertEquals(2, mails.map { it.first }.distinct().size)
    }

    @Test fun `heartbeats join into one period until there is a gap`() {
        val repo = R2dbcUptimeRepository(db); val t = Instant.parse("2001-01-01T00:00:00Z")
        runBlocking { for (s in listOf(0L, 15, 60, 200, 230)) AvailabilityService(repo, Clock.fixed(t.plusSeconds(s), ZoneOffset.UTC)).beat() }
        assertEquals(listOf(Span(t, t.plusSeconds(60)), Span(t.plusSeconds(200), t.plusSeconds(230))), runBlocking { repo.periods() }.filter { it.from < t.plusSeconds(999) })
        val now = client("MEMBER").get().uri("/api/v1/availability?months=1").exchange().expectStatus().isOk.json().single()
        assertTrue(now["month"].stringValue().matches(Regex("\\d{4}-\\d{2}")) && now["percent"].isNumber)
    }

    private fun receiptsAt(at: Instant) = runBlocking { ReceiptService(R2dbcReceiptRepository(db), receivables, sender, Clock.fixed(at, ZoneOffset.UTC), Duration.ZERO).processDue() }
    /** Aviso de Nuvei firmado con la clave de prueba. */
    private fun notice(link: String, tx: String, status: Int, detail: Int) {
        val stoken = NuveiAuth.stoken(tx, "APP", "u1", "k")
        val callback = client().get().uri("/api/v1/nuvei-account").exchange().json()["callbackUrl"].stringValue().substringAfter("example.com")
        http.post().uri(callback).contentType(MediaType.APPLICATION_JSON).bodyValue("""{"transaction":{"id":"$tx","status":"$status","status_detail":"$detail","dev_reference":"$link","amount":115.0,"authorization_code":"TEST00","application_code":"APP","stoken":"$stoken"},"user":{"id":"u1"}}""")
            .exchange().expectStatus().is2xxSuccessful
    }

    @Test fun `an abandoned confirmation is shown and can be sent again`() {
        val id = charge("eva", LocalDate.parse("2027-03-10"))["id"].stringValue()
        client().post().uri("/api/v1/obligations/$id/payments").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"channel":"CASH","amountCents":11500}""").exchange().expectStatus().isCreated
        fun failed() = client("MEMBER").get().uri("/api/v1/receipts/failed").exchange().expectStatus().isOk.json()
        fun retry(id: String) = client("MEMBER").post().uri("/api/v1/receipts/$id/retry").exchange()
        val t = Instant.now().plusSeconds(1)
        status = 500; for (h in 0L..5) { assertEquals(0, failed().size()); receiptsAt(t.plusSeconds(h * 50_000)) }
        val r = failed().single(); assertEquals("eva@example.com false 11500", "${r["payerEmail"].stringValue()} ${r["refund"].booleanValue()} ${r["amountCents"].intValue()}")
        status = 200; retry(r["id"].stringValue()).expectStatus().isAccepted; retry(r["id"].stringValue()).expectStatus().isEqualTo(409); retry("${UUID.randomUUID()}").expectStatus().isEqualTo(409)
        receiptsAt(t.plusSeconds(400_000)); assertEquals(0, failed().size()); assertEquals(7, mails.size)
    }

    @Test fun `the payer sees the privacy notice of the organization`() {
        val token = charge("eva", LocalDate.parse("2027-03-10"))["paymentUrl"].stringValue().substringAfter("/p/")
        fun save(url: String, role: String = "OWNER") = client(role).put().uri("/api/v1/privacy-notice").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"url":"$url"}""").exchange()
        fun pages() = listOf("/p/$token", "/p/$token/reclamo").map { http.get().uri(it).exchange().expectStatus().isOk.expectBody(String::class.java).returnResult().responseBody!! }
        assertTrue(pages().none { "Aviso de privacidad" in it })
        for (bad in listOf("http://andes.ec/p", "javascript:alert(1)", "https://localhost/p")) save(bad).expectStatus().isBadRequest
        save("https://andes.ec/p", "MEMBER").expectStatus().isForbidden; save("https://andes.ec/p?a=1&b=2").expectStatus().isOk
        assertTrue(pages().all { "href=\"https://andes.ec/p?a=1&amp;b=2\"" in it })
        save("").expectStatus().isOk; assertTrue(pages().none { "Aviso de privacidad" in it })
    }

    @Test fun `each card payment and refund is confirmed once by email with its transaction and authorization`() {
        val c = charge("eva", LocalDate.parse("2027-03-10")); val id = c["id"].stringValue(); val link = UUID.randomUUID()
        DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { it.createStatement().execute("INSERT INTO payment_link (id, org_id, obligation_id, url, status, created_at, expires_at) VALUES ('$link', '$org', '$id', 'https://x', 'OPEN', now(), now() + interval '1 hour')") }
        notice("$link", "DF-1$link".take(40), 1, 3); notice("$link", "DF-1$link".take(40), 1, 3)
        val now = Instant.now().plusSeconds(1)
        status = 500; receiptsAt(now); receiptsAt(now); assertEquals(1, mails.size); status = 200; receiptsAt(now.plusSeconds(120)); receiptsAt(now.plusSeconds(9999))
        assertEquals(2, mails.size); assertEquals(1, mails.map { it.first }.distinct().size) // el reintento lleva la misma clave
        val mail = mails.last().second
        assertEquals("eva@example.com Confirmación de tu pago a Colegio \"Andes\"", "${mail["to"][0].stringValue()} ${mail["subject"].stringValue()}")
        for (part in listOf("Valor: US$ 115.00", "Transacción: DF-1", "Autorización: TEST00", c["paymentUrl"].stringValue())) assertTrue(part in mail["text"].stringValue(), part)
        notice("$link", "DF-1$link".take(40), 2, 7); receiptsAt(Instant.now().plusSeconds(1))
        assertEquals(3, mails.size); assertTrue("Devolución" in mails.last().second["subject"].stringValue())
    }

    companion object {
        private val JSON = JsonMapper()
        private val mails = CopyOnWriteArrayList<Pair<String, JsonNode>>()
        @Volatile private var status = 200

        private val server = HttpServer.create().port(0).route { r ->
            r.post("/emails") { req, res ->
                val key = req.requestHeaders()["Idempotency-Key"]
                req.receive().aggregate().asString().flatMap { mails += key to JSON.readTree(it); res.status(status).sendString(Mono.just("""{"id":"m"}""")).then() }
            }
        }.bindNow()

        private val pg = TestDatabase.start()

        @JvmStatic @DynamicPropertySource fun properties(registry: DynamicPropertyRegistry) {
            registry.add("DB_HOST") { pg.host }
            registry.add("DB_PORT") { pg.port }
            registry.add("DB_NAME") { pg.database }
            registry.add("DB_USER") { pg.user }
            registry.add("DB_PASSWORD") { pg.password }
            registry.add("MANAGEMENT_JWKS_URI") { "http://management.invalid/.well-known/jwks.json" }
            registry.add("PUBLIC_URL") { "https://cobros.example.com" }
            registry.add("CREDENTIALS_KEY") { "MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE=" }
            registry.add("RESEND_BASE_URL") { "http://localhost:${server.port()}" }
            registry.add("RESEND_API_KEY") { "re_test" }
            registry.add("MAIL_FROM") { "STUVVION <no-reply@stuvvion.example>" }
        }
    }
}
