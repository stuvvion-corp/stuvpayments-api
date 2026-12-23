package org.stuvvion.stuvpayments

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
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
import org.stuvvion.stuvpayments.accounts.api.NuveiAccountsApi
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.reminders.adapter.R2dbcReminderRepository
import org.stuvvion.stuvpayments.reminders.application.MailSender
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
    @Autowired lateinit var accounts: NuveiAccountsApi
    @Autowired lateinit var sender: MailSender
    @Autowired lateinit var tx: TransactionRunner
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
