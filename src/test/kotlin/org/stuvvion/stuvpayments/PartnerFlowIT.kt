package org.stuvvion.stuvpayments

import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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
import org.stuvvion.stuvpayments.support.TestDatabase
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Socios y marca blanca, con PostgreSQL real. */
@Tag("integration")
@SpringBootTest(properties = ["stuvpayments.cors.allowed-origins=https://web.example.com"])
class PartnerFlowIT {
    @Autowired lateinit var context: ApplicationContext
    private lateinit var http: WebTestClient

    @BeforeEach fun setUp() {
        http = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).build()
    }

    private fun client(of: UUID, role: String = "OWNER") = http.mutateWith(mockJwt().jwt { it.subject("ana").claim("org_id", of.toString()).claim("role", role) })
    private fun WebTestClient.ResponseSpec.json(): JsonNode = JSON.readTree(expectBody(String::class.java).returnResult().responseBody!!)
    private fun send(of: UUID, method: String, uri: String, body: String, role: String = "OWNER") =
        (if (method == "PUT") client(of, role).put() else client(of, role).post()).uri(uri).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()
    private fun html(path: String) = http.get().uri(path).exchange().expectStatus().isOk.expectBody(String::class.java).returnResult().responseBody!!

    private fun charge(of: UUID) = send(of, "POST", "/api/v1/obligations", """{"reference":"S-${UUID.randomUUID()}","payerName":"Luz","payerEmail":"luz@example.com","concept":"Cuota","amountCents":700,"vatPercent":0}""")
        .expectStatus().isCreated.json()["paymentUrl"].stringValue().removePrefix("https://cobros.example.com")

    @Test fun `the web app on its own domain may call the API and load the partner logo`() {
        fun preflight(path: String, origin: String) = http.options().uri("https://api.example.com$path").header("Origin", origin)
            .header("Access-Control-Request-Method", "GET").header("Access-Control-Request-Headers", "x-correlation-id").exchange()
        for (path in listOf("/api/v1/summary", "/brand/$PARTNER.png")) {
            preflight(path, "https://web.example.com").expectStatus().isOk.expectHeader().valueEquals("Access-Control-Allow-Origin", "https://web.example.com")
            preflight(path, "https://otra.example.com").expectStatus().isForbidden
        }
    }

    @Test fun `a merchant joins with a code, its pages take the partner brand and the partner only sees totals`() {
        val merchant = UUID.randomUUID()
        val page = charge(merchant)
        send(merchant, "PUT", "/api/v1/partner/brand", """{"name":"X","color":"#000000"}""").expectStatus().isForbidden
        send(PARTNER, "PUT", "/api/v1/partner/brand", """{"name":"Red <Sur>","color":"#FFEE00"}""").expectStatus().isBadRequest
        send(PARTNER, "PUT", "/api/v1/partner/brand", """{"name":"Red <Sur>","color":"#1d4ed8","support":"soporte@sur.ec"}""").expectStatus().isOk
        client(PARTNER).put().uri("/api/v1/partner/logo").contentType(MediaType.IMAGE_PNG).bodyValue(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9)).exchange().expectStatus().isBadRequest
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)
        client(PARTNER).put().uri("/api/v1/partner/logo").contentType(MediaType.IMAGE_PNG).bodyValue(png).exchange().expectStatus().isNoContent
        http.get().uri("/brand/$PARTNER.png").exchange().expectStatus().isOk.expectHeader().contentType(MediaType.IMAGE_PNG)
        assertFalse("Red &lt;Sur&gt;" in html(page))

        val code = send(PARTNER, "POST", "/api/v1/partner/invites", """{"label":"Colegio"}""").expectStatus().isCreated.json()["code"].stringValue()
        send(merchant, "POST", "/api/v1/partner-link", """{"code":"$code"}""", "MEMBER").expectStatus().isForbidden
        send(merchant, "POST", "/api/v1/partner-link", """{"code":"$code"}""").expectStatus().isOk
        send(UUID.randomUUID(), "POST", "/api/v1/partner-link", """{"code":"$code"}""").expectStatus().isNotFound

        val branded = html(page)
        assertTrue("Red &lt;Sur&gt;" in branded && "#1D4ED8" in branded && "/brand/$PARTNER.png" in branded)
        val row = client(PARTNER).get().uri("/api/v1/partner/merchants").exchange().expectStatus().isOk.json()[0]
        assertEquals(700L, row["pendingCents"].longValue())
        assertFalse("luz@example.com" in row.toString())
        client(merchant).get().uri("/api/v1/partner/merchants").exchange().expectStatus().isForbidden
        val rate = "/api/v1/partner/merchants/$merchant/commission"
        send(merchant, "PUT", rate, """{"bps":150}""").expectStatus().isForbidden
        send(PARTNER, "PUT", rate, """{"bps":6000}""").expectStatus().isBadRequest
        send(PARTNER, "PUT", rate, """{"bps":150}""").expectStatus().isNoContent
        send(merchant, "POST", "/api/v1/obligations/${client(merchant).get().uri("/api/v1/obligations").exchange().json()[0]["id"].stringValue()}/payments", """{"channel":"CASH","amountCents":700}""").expectStatus().isCreated
        assertEquals(11L, client(PARTNER).get().uri("/api/v1/partner/merchants").exchange().json()[0]["commissionCents"].longValue())
        assertEquals(150, client(merchant).get().uri("/api/v1/partner").exchange().json()["commissionBps"].intValue())
        client(PARTNER).get().uri("/api/v1/partner/merchants?month=ayer").exchange().expectStatus().isBadRequest

        client(merchant).delete().uri("/api/v1/partner-link").exchange().expectStatus().isNoContent
        assertFalse("Red &lt;Sur&gt;" in html(page))
        assertEquals(0, client(PARTNER).get().uri("/api/v1/partner/merchants").exchange().json().size())
    }

    companion object {
        private val JSON = JsonMapper()
        private val PARTNER: UUID = UUID.randomUUID()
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
            registry.add("PARTNER_ORG_IDS") { PARTNER.toString() }
        }
    }
}
