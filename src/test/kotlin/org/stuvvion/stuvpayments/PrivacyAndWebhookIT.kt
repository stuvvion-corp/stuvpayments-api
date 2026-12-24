package org.stuvvion.stuvpayments

import java.net.InetAddress
import java.sql.DriverManager
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
import org.springframework.web.reactive.function.client.WebClient
import org.stuvvion.stuvpayments.collections.adapter.persistence.R2dbcPersonalDataRepository
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.collections.application.PersonalDataService
import org.stuvvion.stuvpayments.shared.application.SecretCipher
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.support.TestDatabase
import org.stuvvion.stuvpayments.webhooks.adapter.HttpWebhookSender
import org.stuvvion.stuvpayments.webhooks.adapter.PublicAddresses
import org.stuvvion.stuvpayments.webhooks.adapter.R2dbcWebhookRepository
import org.stuvvion.stuvpayments.webhooks.application.WebhookSender
import org.stuvvion.stuvpayments.webhooks.application.WebhookService
import org.stuvvion.stuvpayments.webhooks.domain.WebhookRules
import reactor.netty.http.server.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Eliminación de datos personales y avisos al sistema de la organización, con PostgreSQL real y un servidor local que recibe los avisos. */
@Tag("integration")
@SpringBootTest
class PrivacyAndWebhookIT {
    @Autowired lateinit var context: ApplicationContext
    @Autowired lateinit var db: DatabaseClient
    @Autowired lateinit var tx: TransactionRunner
    @Autowired lateinit var holders: List<PersonalDataHolder>
    @Autowired lateinit var cipher: SecretCipher
    private val org: UUID = UUID.randomUUID()
    private lateinit var http: WebTestClient

    @BeforeEach fun setUp() {
        http = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).build()
        status = 200; received.clear()
    }

    private fun client(of: UUID = org, role: String = "OWNER") = http.mutateWith(mockJwt().jwt { it.subject("ana").claim("org_id", of.toString()).claim("role", role) })
    private fun WebTestClient.ResponseSpec.json(): JsonNode = JSON.readTree(expectBody(String::class.java).returnResult().responseBody!!)
    private fun post(uri: String, body: String = "{}", of: UUID = org, role: String = "OWNER") = client(of, role).post().uri(uri).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
    private fun rows(q: String): Long = DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { c -> c.createStatement().executeQuery(q).use { it.next(); it.getLong(1) } }

    private fun charge(of: UUID = org, signer: String = CEDULA): String {
        val id = post("/api/v1/obligations", """{"reference":"CI-$CEDULA-${UUID.randomUUID()}","payerName":"Luz Paz","payerEmail":"Luz@Example.com","concept":"Pensión de Leo Paz","amountCents":500,"vatPercent":0,
            "buyer":{"idType":"CEDULA","idNumber":"$CEDULA","name":"Luz Paz"}}""", of).expectStatus().isCreated.json()["id"].stringValue()
        val statement = client(of).get().uri("/api/v1/obligations/$id/signatures/statement").exchange().expectStatus().isOk.json()["statement"].stringValue()
        post("/api/v1/obligations/$id/signatures", JSON.writeValueAsString(mapOf("signerName" to "Luz Paz", "signerDocument" to signer, "statement" to statement, "image" to PNG)), of).expectStatus().isCreated
        return id
    }
    private fun pay(id: String) = post("/api/v1/obligations/$id/payments", """{"channel":"CASH","amountCents":500}""").expectStatus().isCreated.json()["id"].stringValue()
    private fun detail(id: String) = client().get().uri("/api/v1/obligations/$id").exchange().expectStatus().isOk.json()["obligation"]
    private fun signer(id: String) = client().get().uri("/api/v1/obligations/$id/signatures").exchange().json()[0]["signerName"].stringValue()

    @Test fun `who only signed a charge is found by their document`() {
        val id = charge(signer = "AB-123456"); post("/api/v1/obligations/$id/cancel").expectStatus().isOk
        post("/api/v1/personal-data/erasures", """{"identifier":"ab-123456"}""").expectStatus().isOk.json().let { assertEquals(1, it["erased"].intValue()) }
        assertEquals("", signer(id))
    }

    @Test fun `erasing keeps what backs a payment for seven years and touches nobody else`() {
        val other = UUID.randomUUID(); charge(other)
        val pending = charge(); val cancelled = charge().also { post("/api/v1/obligations/$it/cancel").expectStatus().isOk }; val paid = charge().also { pay(it) }
        val until = LocalDate.now(ZoneId.of("America/Guayaquil")).plusYears(7)
        val expected = """{"erased":1,"retained":1,"pending":1,"retainedUntil":"$until","otherErased":0,"otherRetained":0}"""
        post("/api/v1/personal-data/erasures", """{"identifier":"luz@example.com"}""", role = "MEMBER").expectStatus().isForbidden
        assertEquals(JSON.readTree(expected), post("/api/v1/personal-data/preview", """{"identifier":"$CEDULA"}""").expectStatus().isOk.json())
        assertEquals("Luz Paz", detail(cancelled)["payerName"].stringValue())
        assertEquals(JSON.readTree(expected), post("/api/v1/personal-data/erasures", """{"identifier":"luz@example.com"}""").expectStatus().isOk.json())

        val gone = detail(cancelled).toString()
        for (text in listOf("Luz", CEDULA, "Leo")) assertFalse(gone.contains(text, true), text)
        assertEquals("", signer(cancelled))
        assertEquals("Luz@Example.com", detail(pending)["payerEmail"].stringValue())
        assertEquals("" to "Luz Paz", detail(paid).let { it["payerEmail"].stringValue() to it["payerName"].stringValue() }); assertEquals("Luz Paz", signer(paid))
        assertEquals(1L, rows("SELECT count(*) FROM obligation WHERE org_id = '$other' AND payer_name = 'Luz Paz'"))
        assertEquals(0L, rows("SELECT count(*) FROM audit_event WHERE org_id = '$org' AND target LIKE '%$CEDULA%'"))

        fun eraseDue(day: LocalDate) = runBlocking {
            PersonalDataService(R2dbcPersonalDataRepository(db), holders, tx, Clock.fixed(day.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)).eraseDue()
        }
        eraseDue(until.minusDays(1)); assertEquals("Luz Paz", detail(paid)["payerName"].stringValue())
        eraseDue(until.plusDays(1)); assertEquals("Datos eliminados", detail(paid)["payerName"].stringValue()); assertEquals("", signer(paid))
        assertEquals("PAID" to 500, detail(paid).let { it["status"].stringValue() to it["amountCents"].intValue() })
    }

    // ---- avisos ----
    private fun configure(url: String = "http://localhost:${server.port()}/aviso", role: String = "OWNER") = client(role = role).put().uri("/api/v1/webhook").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"url":"$url"}""").exchange()
    private fun service(sender: WebhookSender, minutes: Long = 0) = WebhookService(R2dbcWebhookRepository(db), sender, cipher, Clock.fixed(Instant.now().plus(Duration.ofMinutes(minutes)), ZoneOffset.UTC), true)
    private fun run(minutes: Long = 0) = runBlocking { service(HttpWebhookSender(WebClient.builder(), true), minutes).processDue() }
    private fun deliveries() = client().get().uri("/api/v1/webhook/deliveries").exchange().expectStatus().isOk.json().toList()

    @Test fun `the organization's system hears about payments and refunds, signed`() {
        pay(charge()); run(); assertEquals(0, received.size)
        configure(role = "MEMBER").expectStatus().isForbidden
        val secret = configure().expectStatus().isOk.json()["secret"].stringValue()
        assertTrue(configure().json()["secret"].isNull); assertEquals(0L, rows("SELECT count(*) FROM webhook WHERE secret_cipher LIKE '%whsec%'"))
        val id = charge(); val payment = pay(id); post("/api/v1/payments/$payment/refund").expectStatus().isOk
        run()
        val events = received.map { JSON.readTree(it.third) }
        assertEquals(listOf("charge.paid", "charge.refunded"), events.map { it["type"].stringValue() })
        assertEquals("$id 500 CASH", events[0]["data"].let { "${it["obligationId"].stringValue()} ${it["amountCents"]} ${it["channel"].stringValue()}" })
        for ((eventId, signature, body) in received) {
            assertEquals(WebhookRules.signature(secret, signature.substringAfter("t=").substringBefore(',').toLong(), body), signature); assertEquals(eventId, JSON.readTree(body)["id"].stringValue()); assertFalse(body.contains("Luz"))
        }
    }

    @Test fun `a failed notice is repeated with the same id and can be sent again by hand`() {
        configure(); pay(charge()); status = 500
        run(); run(); assertEquals(1, received.size)
        var minutes = 0L; repeat(12) { minutes += 1441; run(minutes) }
        assertEquals(9, received.size); assertEquals(1, received.map { it.first }.distinct().size)
        assertEquals("500 false", deliveries().single().let { "${it["lastStatus"]} ${it["pending"].booleanValue()}" })
        status = 204; post("/api/v1/webhook/deliveries/${deliveries().single()["id"].stringValue()}/retry").expectStatus().isAccepted
        run(); assertFalse(deliveries().single()["deliveredAt"].isNull)
        client().delete().uri("/api/v1/webhook").exchange().expectStatus().isNoContent
        pay(charge()); run(); assertEquals(10, received.size)
    }

    @Test fun `notices never go to internal addresses`() {
        for (bad in listOf("http://example.com/x", "https://localhost/x", "https://10.0.0.1/x", "https://2130706433/x", "https://[::1]/x", "https://db.internal/x", "https://u:p@example.com/x", "https://example.com:8080/x"))
            assertTrue(runCatching { WebhookRules.url(bad, false) }.isFailure, bad)
        WebhookRules.url("https://sistema.gob.ec/avisos?x=1", false)
        for (internal in listOf("127.0.0.1", "10.1.2.3", "169.254.169.254", "192.168.1.1", "100.64.0.1", "::1", "fd00::1", "::ffff:10.0.0.1", "64:ff9b::a00:1")) assertTrue(PublicAddresses.isInternal(InetAddress.getByName(internal)), internal)
        assertFalse(PublicAddresses.isInternal(InetAddress.getByName("8.8.8.8")))
        // Un nombre permitido que resuelve a una dirección interna tampoco llega.
        assertEquals(0, runBlocking { HttpWebhookSender(WebClient.builder(), false).post("http://localhost:${server.port()}/aviso", emptyMap(), "{}") }); assertEquals(0, received.size)
    }

    companion object {
        private val JSON = JsonMapper()
        private const val CEDULA = "1710034065"
        private val PNG = Base64.getEncoder().encodeToString(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(20))
        /** Identificador, firma y cuerpo. */
        private val received = CopyOnWriteArrayList<Triple<String, String, String>>()
        @Volatile private var status = 200
        private val server = HttpServer.create().port(0).route { r ->
            r.post("/aviso") { req, res ->
                req.receive().aggregate().asString().flatMap { received += Triple(req.requestHeaders()["Stuvpayments-Event-Id"].orEmpty(), req.requestHeaders()["Stuvpayments-Signature"].orEmpty(), it); res.status(status).send().then() }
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
            registry.add("stuvpayments.webhooks.allow-local") { "true" }
        }
    }
}
