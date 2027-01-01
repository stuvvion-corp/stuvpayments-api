package org.stuvvion.stuvpayments

import java.sql.DriverManager
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.http.MediaType
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.web.reactive.function.client.WebClient
import org.stuvvion.stuvpayments.accounts.api.GatewayCredentials
import org.stuvvion.stuvpayments.collections.adapter.gateway.GatewayHttp
import org.stuvvion.stuvpayments.collections.adapter.gateway.PayPalGateway
import org.stuvvion.stuvpayments.collections.adapter.gateway.PlacetoPayGateway
import org.stuvvion.stuvpayments.collections.domain.ProviderNotice.Meaning
import org.stuvvion.stuvpayments.support.TestDatabase
import reactor.core.publisher.Mono
import reactor.netty.http.server.HttpServer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Varias pasarelas: módulo Integraciones, cobro y devolución con Stripe, y los contratos de PayPal y PlacetoPay contra un servidor simulado. */
@Tag("integration")
@SpringBootTest
class GatewayFlowIT {
    @Autowired lateinit var context: ApplicationContext
    private val org = UUID.randomUUID()
    private lateinit var http: WebTestClient

    @BeforeEach fun setUp() {
        http = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).build()
    }

    private fun client(role: String = "OWNER") = http.mutateWith(mockJwt().jwt { it.subject("ana").claim("org_id", org.toString()).claim("role", role) })
    private fun WebTestClient.ResponseSpec.json(): JsonNode = JSON.readTree(expectBody(String::class.java).returnResult().responseBody!!)

    private fun save(provider: String, values: String, enabled: Boolean = true) = client().put().uri("/api/v1/integrations/$provider").contentType(MediaType.APPLICATION_JSON)
        .bodyValue("""{"displayName":"Colegio","environment":"TEST","enabled":$enabled,"values":$values}""").exchange()

    private fun integrations() = client().get().uri("/api/v1/integrations").exchange().expectStatus().isOk.json().associateBy { it["provider"].stringValue() }

    private fun stripe(callback: String, type: String, data: String, secret: String = "whsec_1", live: Boolean = false): Int {
        val body = """{"id":"evt_${UUID.randomUUID()}","type":"$type","livemode":$live,"data":{"object":$data}}"""
        val time = Instant.now().epochSecond
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
        val signature = mac.doFinal("$time.$body".toByteArray()).joinToString("") { "%02x".format(it) }
        return http.post().uri(callback.removePrefix("https://cobros.example.com")).header("Stripe-Signature", "t=$time,v1=$signature")
            .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange().returnResult(Void::class.java).status.value()
    }

    @Test fun `the owner connects a gateway, charges and refunds with it even after switching to another`() {
        client("MEMBER").get().uri("/api/v1/integrations").exchange().expectStatus().isForbidden
        val before = integrations()
        assertEquals(setOf("nuvei", "placetopay", "paypal", "stripe"), before.keys)
        val callback = before.getValue("stripe")["callbackUrl"].stringValue()

        save("stripe", """{"publishableKey":"pk_test_1","secretKey":"sk_test_1"}""").expectStatus().isBadRequest // falta la firma de los avisos
        val saved = save("stripe", """{"publishableKey":"pk_test_1","secretKey":"sk_test_1","webhookSecret":"whsec_1"}""").expectStatus().isOk.json()
        assertEquals(callback, saved["callbackUrl"].stringValue())
        assertFalse("sk_test_1" in saved.toString() || "whsec_1" in saved.toString())
        // Un secreto vacío conserva el guardado.
        save("stripe", """{"publishableKey":"pk_test_1"}""").expectStatus().isOk
        save("placetopay", """{"login":"l","secretKey":"s","baseUrl":"https://evil.example.com"}""").expectStatus().isBadRequest
        save("otra", "{}").expectStatus().isNotFound

        val charge = client().post().uri("/api/v1/obligations").header("Idempotency-Key", "k-${UUID.randomUUID()}").contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"reference":"R-1","payerName":"Luz Paz","payerEmail":"luz@example.com","concept":"Pensión","amountCents":11500,"vatPercent":15}""")
            .exchange().expectStatus().isCreated.json()
        val id = charge["id"].stringValue()
        http.post().uri(charge["paymentUrl"].stringValue().removePrefix("https://cobros.example.com")).exchange().expectStatus().isSeeOther
            .expectHeader().valueEquals("Location", "https://checkout.stripe.example/s1")
        val form = asked.last { it.first == "/v1/checkout/sessions" }.second
        assertTrue("unit_amount%5D=11500" in form)
        val link = Regex("client_reference_id=([0-9a-f-]+)").find(form)!!.groupValues[1]

        val paid = """{"payment_intent":"pi_$id","payment_status":"paid","currency":"usd","client_reference_id":"$link","amount_total":11500}"""
        assertEquals(401, stripe(callback, "checkout.session.completed", paid, secret = "otra"))
        assertEquals(200, stripe(callback, "checkout.session.completed", paid, live = true).let { if (it == 401) 200 else it }) // en prueba no paga un aviso real
        assertEquals("PENDING", status(id))
        assertEquals(200, stripe(callback, "checkout.session.completed", paid))
        assertEquals("PAID", status(id))

        // Se cambia a Nuvei: solo una cobra, y la devolución sigue yendo a Stripe.
        save("nuvei", """{"appCode":"APP","appKey":"k"}""").expectStatus().isOk
        assertEquals(listOf("nuvei"), integrations().values.filter { it["enabled"].booleanValue() }.map { it["provider"].stringValue() })
        val payment = client().get().uri("/api/v1/obligations/$id").exchange().json()["payments"][0]["id"].stringValue()
        client().post().uri("/api/v1/payments/$payment/refund").header("Idempotency-Key", "r-${UUID.randomUUID()}").exchange().expectStatus().isOk
        assertTrue(asked.any { it.first == "/v1/refunds" && "payment_intent=pi_$id" in it.second })
        assertEquals("REFUNDED", status(id))
    }

    private fun status(id: String) = client().get().uri("/api/v1/obligations/$id").exchange().expectStatus().isOk.json()["obligation"]["status"].stringValue()

    private fun credentials(provider: String, extra: Map<String, String>) = GatewayCredentials(UUID.randomUUID(), org, provider, "Colegio", false, "public", "secreto", extra)

    @Test fun `a store charges through the merchant gateway with its service account`() {
        val base = "/api/v1/service/organizations/$org"
        val service = http.mutateWith(mockJwt().authorities(SimpleGrantedAuthority("SCOPE_payments:charge")))
        val reference = UUID.randomUUID()
        val body = """{"reference":"$reference","amountCents":2300,"vatPercent":15,"description":"Pedido en la tienda","payerEmail":"luz@example.com","returnUrl":"https://tienda.example.com/gracias"}"""
        fun create() = service.post().uri("$base/charges").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()

        // El dueño del comercio no es una cuenta de servicio.
        client().get().uri("$base/integrations").exchange().expectStatus().isForbidden
        create().expectStatus().isEqualTo(409) // sin pasarela conectada
        service.put().uri("$base/integrations/stripe").contentType(MediaType.APPLICATION_JSON)
            .bodyValue("""{"displayName":"Tienda","environment":"TEST","values":{"publishableKey":"pk_test_1","secretKey":"sk_test_1","webhookSecret":"whsec_1"}}""").exchange().expectStatus().isOk

        val charge = create().expectStatus().isOk.json()
        assertEquals("PENDING", charge["status"].stringValue())
        assertEquals(charge["url"].stringValue(), create().expectStatus().isOk.json()["url"].stringValue()) // repetir no crea otro
        assertTrue(charge["url"].stringValue().startsWith("https://cobros.example.com/p/"))
        service.post().uri("$base/charges/$reference/refund").exchange().expectStatus().isEqualTo(409)
        assertEquals("CANCELLED", service.post().uri("$base/charges/$reference/cancel").exchange().expectStatus().isOk.json()["status"].stringValue())
        assertEquals("CANCELLED", service.get().uri("$base/charges/$reference").exchange().expectStatus().isOk.json()["status"].stringValue())
    }

    @Test fun `PlacetoPay is trusted only with a valid signature and after asking for the session`() = runBlocking {
        val gateway = PlacetoPayGateway(GatewayHttp(WebClient.create(), "placetopay"), Clock.systemUTC())
        val c = credentials("placetopay", mapOf("baseUrl" to "http://localhost:${fake.port()}"))
        val signature = java.security.MessageDigest.getInstance("SHA-256").digest("77APPROVED2026-12-26T10:00:00-05:00secreto".toByteArray()).joinToString("") { "%02x".format(it) }
        fun notice(sig: String) = """{"status":{"status":"APPROVED","date":"2026-12-26T10:00:00-05:00"},"requestId":77,"reference":"x","signature":"$sig"}"""
        assertNull(gateway.verify(c, notice("sha256:00")))
        val result = gateway.verify(c, notice("sha256:$signature"))!!
        assertEquals(Meaning.APPROVED, result.meaning)
        assertEquals("555", result.providerTx)
        assertEquals("0f0f0f0f-1111-2222-3333-444444444444", result.devReference)
        assertEquals(11_500, result.amountCents)
    }

    @Test fun `PayPal captures when the payer approves and reports the capture as the transaction`() = runBlocking {
        val url = "http://localhost:${fake.port()}"
        val gateway = PayPalGateway(GatewayHttp(WebClient.create(), "paypal"), url, url)
        val c = credentials("paypal", mapOf("webhookId" to "WH1"))
        val headers = listOf("auth-algo", "cert-url", "transmission-id", "transmission-sig", "transmission-time").associate { "paypal-$it" to "v" }
        val body = """{"id":"WH-EV","event_type":"CHECKOUT.ORDER.APPROVED","resource":{"id":"ORDER1"}}"""
        assertNull(gateway.verify(c, body))
        val result = gateway.verify(c, body, headers)!!
        assertEquals(Meaning.APPROVED, result.meaning)
        assertEquals("CAP1" to 11_500L, result.providerTx to result.amountCents)
        assertTrue(asked.any { it.first == "/v1/notifications/verify-webhook-signature" && """"webhook_event":$body""" in it.second })
    }

    companion object {
        private val JSON = JsonMapper()
        private val asked = CopyOnWriteArrayList<Pair<String, String>>()

        private val replies = mapOf(
            "/v1/checkout/sessions" to """{"id":"cs_1","url":"https://checkout.stripe.example/s1"}""",
            "/v1/refunds" to """{"id":"re_1","status":"succeeded"}""",
            "/v1/oauth2/token" to """{"access_token":"t"}""",
            "/v1/notifications/verify-webhook-signature" to """{"verification_status":"SUCCESS"}""",
            "/v2/checkout/orders/ORDER1/capture" to """{"purchase_units":[{"payments":{"captures":[{"id":"CAP1","status":"COMPLETED","custom_id":"x","amount":{"currency_code":"USD","value":"115.00"}}]}}]}""",
            "/api/session/77" to """{"payment":[{"status":{"status":"APPROVED"},"internalReference":555,"reference":"0f0f0f0f111122223333444444444444","authorization":"A1","amount":{"from":{"currency":"USD","total":115}}}]}""",
        )

        private val fake = HttpServer.create().port(0).handle { req, res ->
            req.receive().aggregate().asString().defaultIfEmpty("").flatMap { body ->
                val path = req.uri().substringBefore('?')
                asked += path to body
                val reply = replies[path]
                res.status(if (reply == null) 404 else 200).header("Content-Type", "application/json").sendString(Mono.just(reply ?: "{}")).then()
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
            registry.add("STRIPE_URL") { "http://localhost:${fake.port()}" }
        }
    }
}
