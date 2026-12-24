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

/** Órdenes de pago y carga masiva de cobros, con PostgreSQL real. */
@Tag("integration")
@SpringBootTest
class DisbursementFlowIT {
    @Autowired lateinit var context: ApplicationContext
    private val org: UUID = UUID.randomUUID()
    private lateinit var http: WebTestClient

    @BeforeEach fun setUp() {
        http = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).build()
    }

    private fun client(of: UUID = org, role: String = "OWNER") = http.mutateWith(mockJwt().jwt { it.subject(if (role == "OWNER") "ana" else "beto").claim("org_id", of.toString()).claim("role", role) })
    private fun WebTestClient.ResponseSpec.text(): String = expectBody(String::class.java).returnResult().responseBody.orEmpty()
    private fun WebTestClient.ResponseSpec.json(): JsonNode = JSON.readTree(text())
    private fun csv(uri: String, body: String, role: String = "OWNER") = client(role = role).post().uri(uri).contentType(MediaType("text", "csv")).bodyValue(body).exchange()
    private fun post(uri: String, body: String = "{}", role: String = "OWNER") = client(role = role).post().uri(uri).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange()

    private val file = "nombre;documento;banco;tipo;cuenta;valor;concepto\n\"=Paz; Luz\";1710034065;Banco A;ahorros;2200112233;12,50;Factura 1\nLeo;0912345675;Banco B;CORRIENTE;3300445566;100;Factura 2"

    @Test fun `a payment order is approved by the owner, downloaded and closed`() {
        csv("/api/v1/disbursements?name=Enero", file.replace("12,50", "doce")).expectStatus().isBadRequest
        val id = csv("/api/v1/disbursements?name=Enero", file, "MEMBER").expectStatus().isCreated.json()["id"].stringValue()
        client(role = "MEMBER").get().uri("/api/v1/disbursements").exchange().expectStatus().isForbidden
        post("/api/v1/disbursements/$id/export").expectStatus().isEqualTo(409)
        post("/api/v1/disbursements/$id/approve", role = "MEMBER").expectStatus().isForbidden
        assertEquals(11_250L, post("/api/v1/disbursements/$id/approve").expectStatus().isOk.json()["totalCents"].longValue())
        val download = post("/api/v1/disbursements/$id/export").expectStatus().isOk.text()
        assertTrue("\"'=Paz; Luz\";1710034065;Banco A;AHORROS;2200112233;12,50" in download)
        post("/api/v1/disbursements/$id/export").expectStatus().isEqualTo(409)
        post("/api/v1/disbursements/$id/export?again=true").expectStatus().isOk
        // Lo que está por pagar no se elimina: el archivo del banco saldría sin cuenta.
        assertEquals(1, post("/api/v1/personal-data/erasures", """{"identifier":"0912345675"}""").json()["otherRetained"].intValue())
        assertEquals("PAID", post("/api/v1/disbursements/$id/paid", """{"reference":"TRX-1"}""").expectStatus().isOk.json()["status"].stringValue())
        post("/api/v1/disbursements/$id/items/3/reject", """{"reason":"Cuenta cerrada"}""").expectStatus().isNoContent
        post("/api/v1/disbursements/$id/cancel").expectStatus().isEqualTo(409)
        val items = client().get().uri("/api/v1/disbursements/$id").exchange().json()["items"]
        assertEquals("••••2233", items[0]["account"].stringValue())
        assertEquals(listOf("PAID", "REJECTED"), items.toList().map { it["status"].stringValue() })
        client(UUID.randomUUID()).get().uri("/api/v1/disbursements/$id").exchange().expectStatus().isNotFound

        // Lo pagado se conserva; lo rechazado se elimina.
        val paid = post("/api/v1/personal-data/erasures", """{"identifier":"1710034065"}""").expectStatus().isOk.json()
        assertEquals(1, paid["otherRetained"].intValue())
        assertEquals(1, post("/api/v1/personal-data/erasures", """{"identifier":"0912345675"}""").json()["otherErased"].intValue())
        assertEquals("Datos eliminados", client().get().uri("/api/v1/disbursements/$id").exchange().json()["items"][1]["name"].stringValue())
    }

    @Test fun `whoever prepares an order does not approve it unless the organization allows it`() {
        val id = csv("/api/v1/disbursements?name=Propia", file).expectStatus().isCreated.json()["id"].stringValue()
        post("/api/v1/disbursements/$id/approve").expectStatus().isEqualTo(409)
        fun allow(role: String) = client(role = role).put().uri("/api/v1/disbursements/settings").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"selfApproval":true}""").exchange()
        allow("MEMBER").expectStatus().isForbidden
        allow("OWNER").expectStatus().isOk
        post("/api/v1/disbursements/$id/approve").expectStatus().isOk
    }

    @Test fun `a bulk load can identify the customer`() {
        client().put().uri("/api/v1/charge-settings").contentType(MediaType.APPLICATION_JSON).bodyValue("""{"requireBuyer":true}""").exchange().expectStatus().isOk
        val result = csv("/api/v1/obligations/import", "referencia,nombre,correo,concepto,valor,iva,identificacion\nB-1,Luz Paz,luz@example.com,Cuota,5,0,1710034065\nB-2,Leo,leo@example.com,Cuota,5,0,").expectStatus().isOk.json()
        assertEquals(1, result["accepted"].intValue())
        assertEquals(3, result["failed"][0]["line"].intValue())
        assertEquals("CEDULA", client().get().uri("/api/v1/obligations").exchange().json()[0]["buyer"]["idType"].stringValue())
    }

    @Test fun `charges are loaded from a file without duplicating them`() {
        val charges = "referencia,nombre,correo,concepto,valor,iva,vence\nA-1,Luz Paz,luz@example.com,Pensión,12.50,0,2027-01-05\nA-2,Leo,no-es-correo,Pensión,10,0,"
        fun load(body: String) = csv("/api/v1/obligations/import", body).expectStatus().isOk.json()
        val first = load(charges)
        assertEquals(1, first["accepted"].intValue())
        assertEquals(3, first["failed"][0]["line"].intValue())
        assertEquals(1, load(charges)["accepted"].intValue())
        assertEquals(2, load(charges.replace("12.50", "13.00"))["failed"].size())
        assertEquals(1, client().get().uri("/api/v1/obligations").exchange().json().size())
        csv("/api/v1/obligations/import", "referencia,nombre\nx,y").expectStatus().isBadRequest
        assertFalse(client().get().uri("/api/v1/obligations").exchange().text().contains("A-2"))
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
        }
    }
}
