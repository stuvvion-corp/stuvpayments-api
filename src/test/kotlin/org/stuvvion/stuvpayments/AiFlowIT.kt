package org.stuvvion.stuvpayments

import java.sql.DriverManager
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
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
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.stuvvion.stuvpayments.ai.application.TokenService
import org.stuvvion.stuvpayments.collections.adapter.nuvei.NuveiAuth
import org.stuvvion.stuvpayments.support.TestDatabase
import reactor.core.publisher.Mono
import reactor.netty.http.HttpProtocol
import reactor.netty.http.server.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** IA de punta a punta. Bedrock y Nuvei son servidores locales que imitan sus contratos. */
@Tag("integration")
@SpringBootTest
class AiFlowIT {
    @Autowired lateinit var context: ApplicationContext
    @Autowired lateinit var tokens: TokenService
    private val org: UUID = UUID.randomUUID()
    private lateinit var http: WebTestClient

    @BeforeEach fun setUp() {
        http = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).build()
        connect(org)
        reply = "hola"; modelStatus = 200; used = 100 to 20; prompts.clear()
    }

    private fun client(of: UUID = org, role: String = "OWNER") =
        http.mutateWith(mockJwt().jwt { it.subject("ana").claim("org_id", of.toString()).claim("role", role).claim("email", "ana@example.com") })
    private fun WebTestClient.ResponseSpec.json(): JsonNode = JSON.readTree(expectBody(String::class.java).returnResult().responseBody!!)
    private fun post(path: String, body: String = "{}", of: UUID = org, role: String = "OWNER") =
        client(of, role).post().uri(path).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()

    private val accounts = mutableMapOf<UUID, String>()
    private fun connect(of: UUID) {
        accounts[of] = client(of).put().uri("/api/v1/nuvei-account").contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"displayName":"Comercio","environment":"TEST","appCode":"APP","appKey":"$KEY"}""").exchange().expectStatus().isOk.json()["callbackUrl"].stringValue().substringAfterLast('/')
    }

    /** Abre la página y envía el aviso de Nuvei. */
    private fun pay(of: UUID, paymentUrl: String, amount: String, tx: String = "AI-${counter.incrementAndGet()}"): String {
        http.post().uri(paymentUrl.removePrefix(PUBLIC)).exchange().expectStatus().isSeeOther
        val ref = JSON.readTree(orders.last())["order"]["dev_reference"].stringValue()
        notice(of, tx, ref, 1, 3, amount)
        return tx
    }
    private fun notice(of: UUID, tx: String, ref: String, status: Int, detail: Int, amount: String) =
        http.post().uri("/webhooks/nuvei/${accounts[of]}").contentType(MediaType.APPLICATION_JSON).bodyValue(
            """{"transaction":{"id":"$tx","status":"$status","status_detail":"$detail","dev_reference":"$ref","amount":"$amount","application_code":"APP",
               "stoken":"${NuveiAuth.stoken(tx, "APP", "u1", KEY)}"},"user":{"id":"u1"}}""",
        ).exchange().expectStatus().isOk

    private fun available(of: UUID = org) = client(of).get().uri("/api/v1/ai/tokens").exchange().expectStatus().isOk.json()["available"].longValue()
    private fun plan(p: Pair<String, Long>?, of: UUID = org) { if (p == null) plans.remove(of.toString()) else plans[of.toString()] = p }
    private fun fund() = plan("ACTIVE" to 5_000L)
    private fun charge(name: String = "Luz Paz", cents: Long = 11_500, due: LocalDate? = null): JsonNode = post("/api/v1/obligations",
        """{"reference":"${UUID.randomUUID()}","payerName":"$name","payerEmail":"luz@example.com","concept":"Pensión","amountCents":$cents,"vatPercent":15,"dueDate":${due?.let { "\"$it\"" }}}""").expectStatus().isCreated.json()
    private fun ask(status: Int = 200) = post("/api/v1/ai/questions", """{"question":"¿quién me debe?"}""").expectStatus().isEqualTo(status).json()
    private fun sql(q: String): Long = DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { c -> c.createStatement().executeQuery(q).use { it.next(); it.getLong(1) } }

    @Test fun `tokens come from the plan in Management, are spent by real use and are reported there`() {
        val charge = charge()
        val reminder = "/api/v1/ai/obligations/${charge["id"].stringValue()}/reminder"
        for (none in listOf(null, "PAST_DUE" to 5_000L, "ACTIVE" to 0L)) {
            plan(none)
            assertEquals("insufficient_tokens", post(reminder, of = org).expectStatus().isEqualTo(402).json()["code"].stringValue())
        }
        assertEquals(0, prompts.size)

        plan("ACTIVE" to 5_000L)
        reply = "Hola {nombre}, tu pago está pendiente."
        val text = post(reminder, """{"tone":"FIRM"}""", role = "MEMBER").expectStatus().isOk.json()["text"].stringValue()
        assertTrue(text.startsWith("Hola Luz Paz,") && charge["paymentUrl"].stringValue() in text, text)
        assertFalse(listOf("Luz", "luz@example.com", "cobros.example.com").any { it in prompts.last() }, prompts.last())
        assertEquals(4_880, available())
        val status = client().get().uri("/api/v1/ai/tokens").exchange().json()
        assertEquals("5000 120", "${status["limit"].longValue()} ${status["used"].longValue()}")

        // Management sin la métrica registrada: se reintenta. Después se marca y no se repite.
        fun report() = runBlocking { tokens.reportUsage() }
        rejection = "UNKNOWN_METRIC"; report()
        rejection = null; reports.clear(); report(); report()
        val mine = reports.flatMap { JSON.readTree(it)["events"].toList() }.filter { it["organizationId"].stringValue() == org.toString() }
        assertEquals("stuvpayments ai.tokens 120 tokens", mine.single().let { "${it["appKey"].stringValue()} ${it["metric"].stringValue()} ${it["quantity"].longValue()} ${it["unit"].stringValue()}" })
    }

    @Test fun `a failed call costs nothing`() {
        fund()
        modelStatus = 400
        assertEquals("ai_unavailable", ask(502)["code"].stringValue())
        assertEquals(5_000, available())
        assertEquals(0L, sql("SELECT count(*) FROM ai_call WHERE status = 'RESERVED'"))
    }

    @Test fun `simultaneous calls cannot spend more than the balance`() {
        fund()
        reply = """{"posible":false}"""
        used = 500 to 200 // siempre menos de lo que se aparta por pregunta (unos 800)
        val pool = Executors.newFixedThreadPool(10)
        val codes = List(10) { pool.submit<Int> { post("/api/v1/ai/questions", """{"question":"¿quién me debe?"}""").returnResult(Void::class.java).status.value() } }.map { it.get() }
        pool.shutdown()
        assertTrue(codes.all { it == 200 || it == 402 } && 402 in codes && 200 in codes, codes.toString())
        assertEquals(5_000L - 700 * codes.count { it == 200 }, available())
    }

    @Test fun `questions become a filter and the database does the sums`() {
        fund()
        val today = LocalDate.now(ZoneId.of("America/Guayaquil"))
        charge("Luz Paz", 11_500, today.minusDays(40)); charge("Luis Ríos", 20_000, today.minusDays(5)); charge("Eva Sol", 900, today.plusDays(5))
        val paid = charge("Leo Mar", 5_000); pay(org, paid["paymentUrl"].stringValue(), "50.00")

        fun names(json: String): Pair<List<String>, Long> { reply = json; return ask().let { a -> a["items"].toList().map { it["payerName"].stringValue() } to a["totalCents"].longValue() } }
        assertEquals(listOf("Luz Paz") to 11_500L, names("""Claro: {"posible":true,"estado":"pendiente","diasVencidoMinimo":31}"""))
        assertEquals(listOf("Luis Ríos", "Luz Paz", "Eva Sol") to 32_400L, names("""{"posible":true,"estado":"pendiente","orden":"importe"}"""))
        assertEquals(listOf("Leo Mar") to 5_000L, names("""{"posible":true,"pagadoDesde":"$today","pagadoHasta":"$today"}"""))
        assertEquals(emptyList<String>() to 0L, names("""{"posible":true,"creadoHasta":"${today.minusDays(1)}","venceDesde":null}"""))
        assertEquals(listOf("Luis Ríos") to 20_000L, names("""{"posible":true,"pagador":"RÍOS","importeMinimo":100,"importeMaximo":"200.00","creadoDesde":"$today"}"""))
        reply = """{"posible":false}"""
        assertFalse(ask()["understood"].booleanValue())
        for (bad in listOf("no sé", """{"posible":true,"estado":"raro"}""", """{"posible":true,"banco":"x"}""", """{"posible":true,"venceDesde":"mañana"}""")) { reply = bad; ask(502) }
    }

    @Test fun `an incident is explained with its data and only inside its organization`() {
        fund()
        pay(org, charge()["paymentUrl"].stringValue(), "100.00")
        val id = client().get().uri("/api/v1/incidents").exchange().json()[0]["id"].stringValue()
        reply = "Revisa el importe."
        assertEquals("Revisa el importe.", post("/api/v1/ai/incidents/$id/explanation").expectStatus().isOk.json()["text"].stringValue())
        assertTrue("expected 115.00, approved 100.00" in prompts.last())
        post("/api/v1/ai/incidents/$id/explanation", of = UUID.randomUUID()).expectStatus().isNotFound
    }

    companion object {
        private const val KEY = "clave-secreta"
        private const val PUBLIC = "https://cobros.example.com"
                private val JSON = JsonMapper()
        private val counter = AtomicInteger()
        private val orders = CopyOnWriteArrayList<String>()
        private val prompts = CopyOnWriteArrayList<String>()
        private val reports = CopyOnWriteArrayList<String>()
        private val plans = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
        @Volatile private var rejection: String? = null
        @Volatile private var reply = ""
        @Volatile private var modelStatus = 200
        @Volatile private var used = 0 to 0

        // El cliente de AWS habla HTTP/2.
        private val server = HttpServer.create().port(0).protocol(HttpProtocol.HTTP11, HttpProtocol.H2C).route { r ->
            r.post("/linktopay/init_order/") { req, res ->
                req.receive().aggregate().asString().flatMap { orders += it; res.sendString(Mono.just("""{"data":{"payment":{"payment_url":"https://link.example.com/abc"}}}""")).then() }
            }
            r.post("/api/v1/oauth/token") { _, res -> res.sendString(Mono.just("""{"access_token":"svc","expires_in":300}""")).then() }
            r.get("/api/v1/organizations/{id}/entitlements") { req, res ->
                val p = plans[req.param("id")]
                if (p == null) res.status(404).send()
                else res.sendString(Mono.just("""{"status":"${p.first}","grants":[{"key":"ai.tokens.monthly","intValue":${p.second}}]}""")).then()
            }
            r.post("/api/v1/usage/events") { req, res ->
                req.receive().aggregate().asString().flatMap { body ->
                    reports += body
                    val rejected = rejection?.let { code -> JSON.readTree(body)["events"].toList().joinToString(",") { """{"index":0,"eventId":"${it["eventId"].stringValue()}","code":"$code"}""" } }.orEmpty()
                    res.sendString(Mono.just("""{"accepted":0,"duplicates":0,"rejected":[$rejected]}""")).then()
                }
            }
            r.post("/model/{id}/converse") { req, res ->
                req.receive().aggregate().asString().flatMap { body ->
                    prompts += body
                    val text = JSON.writeValueAsString(reply)
                    val ok = """{"output":{"message":{"role":"assistant","content":[{"text":$text}]}},"stopReason":"end_turn","usage":{"inputTokens":${used.first},"outputTokens":${used.second},"totalTokens":${used.first + used.second}},"metrics":{"latencyMs":1}}"""
                    res.status(modelStatus).header("Content-Type", "application/json").sendString(Mono.just(if (modelStatus == 200) ok else """{"message":"no"}""")).then()
                }
            }
        }.bindNow()

        private val pg = TestDatabase.start()

        @JvmStatic @DynamicPropertySource fun properties(registry: DynamicPropertyRegistry) {
            System.setProperty("aws.accessKeyId", "test"); System.setProperty("aws.secretAccessKey", "test")
            registry.add("DB_HOST") { pg.host }
            registry.add("DB_PORT") { pg.port }
            registry.add("DB_NAME") { pg.database }
            registry.add("DB_USER") { pg.user }
            registry.add("DB_PASSWORD") { pg.password }
            registry.add("MANAGEMENT_JWKS_URI") { "http://management.invalid/.well-known/jwks.json" }
            registry.add("PUBLIC_URL") { PUBLIC }
            registry.add("CREDENTIALS_KEY") { "MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE=" }
            registry.add("NUVEI_TEST_URL") { "http://localhost:${server.port()}" }
            registry.add("stuvpayments.ai.endpoint") { "http://localhost:${server.port()}" }
            registry.add("MANAGEMENT_URL") { "http://localhost:${server.port()}" }
            registry.add("MANAGEMENT_CLIENT_ID") { "stuvvion-stuvpayments" }
            registry.add("MANAGEMENT_CLIENT_SECRET") { "secreto" }
        }
    }
}
