package org.stuvvion.stuvpayments

import java.sql.DriverManager
import java.time.Clock
import java.time.Duration
import java.time.Instant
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
import org.stuvvion.stuvpayments.collections.api.ReceivablesApi
import org.stuvvion.stuvpayments.invoicing.adapter.R2dbcInvoiceRepository
import org.stuvvion.stuvpayments.invoicing.application.InvoiceIssuer
import org.stuvvion.stuvpayments.invoicing.application.InvoicingService
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.support.TestDatabase
import reactor.core.publisher.Mono
import reactor.netty.http.server.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Factura de cada pago de punta a punta. Un servidor local imita a Management y a Facturación: misma clave, misma factura. */
@Tag("integration")
@SpringBootTest
class InvoiceFlowIT {
    @Autowired lateinit var context: ApplicationContext
    @Autowired lateinit var db: DatabaseClient
    @Autowired lateinit var receivables: ReceivablesApi
    @Autowired lateinit var issuer: InvoiceIssuer
    @Autowired lateinit var tx: TransactionRunner
    private val org: UUID = UUID.randomUUID()
    private lateinit var http: WebTestClient

    @BeforeEach fun setUp() {
        http = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).build()
        reply = 202 to ""; state = "AUTHORIZED"; sent.clear(); issued.clear()
        sql("UPDATE invoice SET next_attempt_at = NULL")
    }

    private fun client(role: String = "OWNER") = http.mutateWith(mockJwt().jwt { it.subject("ana").claim("org_id", org.toString()).claim("role", role) })
    private fun WebTestClient.ResponseSpec.json(): JsonNode = JSON.readTree(expectBody(String::class.java).returnResult().responseBody!!)
    private fun WebTestClient.RequestBodySpec.with(json: String) = contentType(MediaType.APPLICATION_JSON).bodyValue(json).exchange()
    private fun sql(q: String) = DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { it.createStatement().execute(q) }
    private fun settings(enabled: Boolean = true, role: String = "OWNER", point: UUID = POINT) = client(role).put().uri("/api/v1/invoicing-settings").with("""{"enabled":$enabled,"emissionPointId":"$point"}""")

    private fun charge(cents: Long = 11_500, buyer: String? = LUZ, vat: Int = 15) = client("MEMBER").post().uri("/api/v1/obligations").header("Idempotency-Key", UUID.randomUUID().toString())
        .with("""{"reference":"${UUID.randomUUID()}","payerName":"Luz Paz","payerEmail":"luz@example.com","concept":"Pensión enero","amountCents":$cents,"vatPercent":$vat${buyer?.let { ""","buyer":$it""" } ?: ""}}""")
    private fun paid(cents: Long = 11_500, buyer: String? = LUZ, vat: Int = 15): String {
        val id = charge(cents, buyer, vat).expectStatus().isCreated.json()["id"].stringValue()
        client().post().uri("/api/v1/obligations/$id/payments").with("""{"channel":"CASH","amountCents":$cents}""").expectStatus().isCreated
        return id
    }
    private fun refund(id: String) {
        val payment = client().get().uri("/api/v1/obligations/$id").exchange().json()["payments"][0]["id"].stringValue()
        client().post().uri("/api/v1/payments/$payment/refund").exchange().expectStatus().isOk
    }
    /** Procesa la cola como si hubieran pasado esos minutos. */
    private fun run(minutes: Long = 0) = runBlocking {
        InvoicingService(R2dbcInvoiceRepository(db), receivables, issuer, tx, Clock.fixed(Instant.now().plus(Duration.ofMinutes(minutes)), ZoneOffset.UTC)).processDue()
    }
    private fun invoice(id: String) = client("MEMBER").get().uri("/api/v1/obligations/$id/invoice").exchange().expectStatus().isOk.json()
    private fun status(id: String) = invoice(id)["status"].stringValue()
    private fun attention() = client().get().uri("/api/v1/invoices/attention").exchange().expectStatus().isOk.json().toList().map { it["obligationId"].stringValue() }

    @Test fun `each payment gets one invoice and only while invoicing is on`() {
        val before = paid()
        settings().expectStatus().isOk
        client().get().uri("/api/v1/obligations/$before/invoice").exchange().expectStatus().isNotFound
        val id = paid()
        state = "SUBMITTED"; run(); assertEquals("SENT", status(id))
        run(); assertEquals("SENT", status(id)) // todavía no toca consultar
        state = "AUTHORIZED"; run(2); run(4); assertEquals("AUTHORIZED", status(id))
        val body = JSON.readTree(sent.single().second)
        assertEquals("05 1710034065 Luz Paz", listOf("idType", "id", "name").joinToString(" ") { body["buyer"][it].stringValue() })
        assertEquals("100.00 FIFTEEN", "${body["lines"][0]["unitPrice"].stringValue()} ${body["lines"][0]["vat"].stringValue()}")
        assertEquals("01 115.00", "${body["payments"][0]["method"].stringValue()} ${body["payments"][0]["total"].stringValue()}")
        assertTrue(tokensFor.contains(org.toString()))
        assertEquals("%PDF", client("MEMBER").get().uri("/api/v1/obligations/$id/invoice.pdf").exchange().expectStatus().isOk.expectBody(String::class.java).returnResult().responseBody)
        settings(false).expectStatus().isOk
        client().get().uri("/api/v1/obligations/${paid()}/invoice").exchange().expectStatus().isNotFound
    }

    @Test fun `if the answer is lost the same request is repeated and there is still one invoice`() {
        settings(); val id = paid()
        reply = 503 to ""; run(); assertEquals("PENDING", status(id))
        reply = 402 to ""; run(2) // sin plan: podría haberse emitido la primera vez
        reply = 202 to ""; run(4); run(8); assertEquals("AUTHORIZED", status(id))
        assertEquals(3, sent.size); assertEquals(1, sent.distinct().size); assertEquals(1, issued.size)
    }

    @Test fun `without an id only small amounts go to the final consumer`() {
        settings(); val small = paid(4_999, null, 0); val large = paid(5_000, null, 0)
        run()
        assertEquals("AUTHORIZED", status(small)); assertEquals("9999999999999", JSON.readTree(sent.single().second)["buyer"]["id"].stringValue())
        assertEquals("NEEDS_DATA", status(large)); assertEquals(listOf(large), attention())
        client("MEMBER").put().uri("/api/v1/obligations/$large/buyer").with(LUZ.replace("1710034065", "1710034066")).expectStatus().isBadRequest
        client("MEMBER").put().uri("/api/v1/obligations/$large/buyer").with(LUZ).expectStatus().isNoContent
        run(); assertEquals("AUTHORIZED", status(large)); assertEquals(emptyList(), attention())
        client().put().uri("/api/v1/obligations/$large/buyer").with(LUZ).expectStatus().isEqualTo(409)
    }

    @Test fun `a rejected invoice can be corrected and is sent again as a new one`() {
        settings(); val id = paid()
        reply = 422 to """{"detail":"buyer.id"}"""; run()
        assertEquals("REJECTED", status(id)); assertTrue(invoice(id)["lastError"].stringValue().contains("buyer.id")); assertEquals(listOf(id), attention())
        reply = 202 to ""
        client().put().uri("/api/v1/obligations/$id/buyer").with("""{"idType":"RUC","idNumber":"1790016919001","name":"Andes SA","address":"Quito"}""").expectStatus().isNoContent
        run(); assertEquals("AUTHORIZED", status(id)); assertEquals(2, sent.map { it.first }.distinct().size)
    }

    @Test fun `a refund cancels an unsent invoice and asks for a credit note after it`() {
        settings(); val unsent = paid(); refund(unsent); run()
        assertEquals("CANCELLED", status(unsent)); assertEquals(0, sent.size)
        val id = paid(); run(); refund(id)
        assertTrue(invoice(id)["needsCreditNote"].booleanValue()); assertEquals(listOf(id), attention())
        fun note(role: String) = client(role).post().uri("/api/v1/obligations/$id/invoice/credit-note").with("""{"number":"001-001-000000009"}""")
        note("MEMBER").expectStatus().isForbidden; note("OWNER").expectStatus().isNoContent
        assertEquals(emptyList(), attention()); note("OWNER").expectStatus().isEqualTo(409)
    }

    @Test fun `the owner chooses one of the issuer's points and totals never exceed what was paid`() {
        settings(role = "MEMBER").expectStatus().isForbidden
        settings(point = UUID.randomUUID()).expectStatus().isBadRequest
        settings().expectStatus().isOk
        assertEquals("001-002 · Colegio Andes (pruebas)", client().get().uri("/api/v1/invoicing-settings").exchange().json()["emissionPoint"].stringValue())
        val id = paid(8_000); run()
        assertEquals(7_999, invoice(id)["totalCents"].intValue()) // 80,00 no es base + 15 % con dos decimales
        charge(buyer = """{"idType":"RUC","idNumber":"1790016919002","name":""}""").expectStatus().isBadRequest
    }

    companion object {
        private val JSON = JsonMapper()
        private val POINT = UUID.randomUUID()
        private val ISSUER = UUID.randomUUID()
        private const val LUZ = """{"idType":"CEDULA","idNumber":"1710034065","name":"Luz Paz"}"""
        /** Clave y cuerpo de cada envío. */
        private val sent = CopyOnWriteArrayList<Pair<String, String>>()
        private val issued = java.util.concurrent.ConcurrentHashMap<String, UUID>()
        private val tokensFor = CopyOnWriteArrayList<String>()
        @Volatile private var reply = 202 to ""
        @Volatile private var state = "AUTHORIZED"
        private fun document(id: Any) = """{"id":"$id","state":"$state","accessKey":"k1","authorizationNumber":"n1","authorizedAt":"2026-12-23T10:00:00Z"}"""

        private val server = HttpServer.create().port(0).route { r ->
            r.post("/api/v1/oauth/token") { _, res -> res.sendString(Mono.just("""{"access_token":"service","expires_in":300}""")) }
            r.post("/api/v1/service/organization-tokens") { req, res ->
                if (req.requestHeaders()["Authorization"] != "Bearer service") res.status(401).send() else
                    req.receive().aggregate().asString().flatMap { tokensFor += JSON.readTree(it)["organizationId"].stringValue(); res.sendString(Mono.just("""{"access_token":"org","expires_in":120}""")).then() }
            }
            r.get("/api/v1/issuers") { _, res -> res.sendString(Mono.just("""[{"id":"$ISSUER","legalName":"Andes SA","tradeName":"Colegio Andes","environment":1,"hasCertificate":true}]""")) }
            r.get("/api/v1/issuers/$ISSUER/emission-points") { _, res -> res.sendString(Mono.just("""[{"id":"$POINT","establishmentCode":"001","code":"002","active":true}]""")) }
            r.post("/api/v1/invoices") { req, res ->
                req.receive().aggregate().asString().flatMap {
                    val key = req.requestHeaders()["Idempotency-Key"]
                    sent += key to it
                    // El 503 imita una respuesta perdida: la factura sí quedó emitida.
                    if (reply.first in setOf(202, 503)) issued.putIfAbsent(key, UUID.randomUUID())
                    res.status(reply.first).sendString(Mono.just(if (reply.first == 202) document(issued[key]!!) else reply.second)).then()
                }
            }
            r.get("/api/v1/invoices/{id}") { req, res -> res.sendString(Mono.just(document(req.param("id")!!))) }
            r.get("/api/v1/invoices/{id}/ride.pdf") { _, res -> res.sendString(Mono.just("%PDF")) }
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
            registry.add("INVOICING_URL") { "http://localhost:${server.port()}" }
            registry.add("MANAGEMENT_URL") { "http://localhost:${server.port()}" }
            registry.add("MANAGEMENT_CLIENT_ID") { "stuvvion-stuvpayments" }
            registry.add("MANAGEMENT_CLIENT_SECRET") { "sas_test" }
        }
    }
}
