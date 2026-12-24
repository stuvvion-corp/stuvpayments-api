package org.stuvvion.stuvpayments

import java.sql.DriverManager
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

/** Remesas con el operador simulado y PostgreSQL real. */
@Tag("integration")
@SpringBootTest
class RemittanceFlowIT {
    @Autowired lateinit var context: ApplicationContext
    private val org: UUID = UUID.randomUUID()
    private lateinit var http: WebTestClient

    @BeforeEach fun setUp() {
        http = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).build()
    }

    private fun client(of: UUID = org, role: String = "OWNER") = http.mutateWith(mockJwt().jwt { it.subject("ana").claim("org_id", of.toString()).claim("role", role) })
    private fun WebTestClient.ResponseSpec.json(): JsonNode = JSON.readTree(expectBody(String::class.java).returnResult().responseBody!!)
    private fun post(uri: String, body: String = "{}", of: UUID = org, role: String = "OWNER") = client(of, role).post().uri(uri).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()

    private fun beneficiary(name: String = "Luz Paz") = post("/api/v1/remittances/beneficiaries", """{"name":"$name","country":"es","method":"BANK_ACCOUNT","document":"1710034065","account":"ES9121000418"}""")
        .expectStatus().isCreated.json()
    private fun quote(beneficiary: String) = post("/api/v1/remittances/quotes", """{"beneficiaryId":"$beneficiary","direction":"SEND","amountCents":10000}""").expectStatus().isCreated.json()
    private fun send(quote: String) = post("/api/v1/remittances", """{"quoteId":"$quote"}""").expectStatus().isCreated.json()

    @Test fun `a transfer is quoted, sent once and traced until it is paid out`() {
        val b = beneficiary()
        assertEquals("••••4065", b["document"].stringValue())
        val q = quote(b["id"].stringValue())
        assertEquals(0L, q["feeCents"].longValue())
        val t = send(q["id"].stringValue())
        assertEquals("SENT", t["status"].stringValue())
        assertEquals(t["id"], send(q["id"].stringValue())["id"])
        val id = t["id"].stringValue()
        assertEquals("IN_TRANSIT", post("/api/v1/remittances/$id/refresh").json()["status"].stringValue())
        val done = post("/api/v1/remittances/$id/refresh").json()
        assertEquals("PAID_OUT", done["status"].stringValue())
        assertEquals(listOf("CREATED", "SENT", "IN_TRANSIT", "PAID_OUT"), done["events"].toList().map { it["status"].stringValue() })
        post("/api/v1/remittances/$id/cancel").expectStatus().isEqualTo(409)
        val stored = DriverManager.getConnection(pg.jdbcUrl, pg.user, pg.password).use { c ->
            c.createStatement().executeQuery("SELECT document || account FROM remittance_beneficiary WHERE org_id = '$org'").use { it.next(); it.getString(1) }
        }
        assertFalse("1710034065" in stored || "ES9121000418" in stored)
    }

    @Test fun `rejected, cancelled and private to the owner`() {
        val rejected = send(quote(beneficiary("RECHAZO Paz")["id"].stringValue())["id"].stringValue())["id"].stringValue()
        assertEquals("REJECTED", post("/api/v1/remittances/$rejected/refresh").json()["status"].stringValue())
        val open = send(quote(beneficiary()["id"].stringValue())["id"].stringValue())["id"].stringValue()
        assertEquals("CANCELLED", post("/api/v1/remittances/$open/cancel").json()["status"].stringValue())
        client(role = "MEMBER").get().uri("/api/v1/remittances").exchange().expectStatus().isForbidden
        client(UUID.randomUUID()).get().uri("/api/v1/remittances/$open").exchange().expectStatus().isNotFound
        assertEquals(0, client(UUID.randomUUID()).get().uri("/api/v1/remittances").exchange().json().size())
    }

    companion object {
        private val JSON = JsonMapper()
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
            registry.add("REMITTANCE_PROVIDER") { "simulator" }
        }
    }
}
