package org.stuvvion.stuvpayments

import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.ApplicationContext
import org.springframework.http.MediaType
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers
import org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockJwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.web.reactive.function.client.WebClient
import org.stuvvion.stuvpayments.support.TestDatabase
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import tools.jackson.databind.json.JsonMapper

/**
 * Prueba de carga corta: `./gradlew loadTest`. Mide en la máquina donde corre, con PostgreSQL al lado: sirve para detectar
 * errores bajo concurrencia y comparar versiones, no para prometer una capacidad del servidor real.
 */
@Tag("load")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LoadTest {
    @Autowired lateinit var context: ApplicationContext
    @LocalServerPort var port: Int = 0

    @Test fun `concurrent charges and payment pages do not fail`() {
        val org = UUID.randomUUID().toString()
        val api = WebTestClient.bindToApplicationContext(context).apply(SecurityMockServerConfigurers.springSecurity()).configureClient()
            .responseTimeout(Duration.ofSeconds(30)).build().mutateWith(mockJwt().jwt { it.subject("ana").claim("org_id", org).claim("role", "OWNER") })
        fun create(n: Int): String = JsonMapper().readTree(
            api.post().uri("/api/v1/obligations").header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""{"reference":"L-$n","payerName":"Luz","payerEmail":"luz@example.com","concept":"Cuota","amountCents":700,"vatPercent":0}""")
                .exchange().expectStatus().isCreated.expectBody(String::class.java).returnResult().responseBody!!,
        )["paymentUrl"].stringValue().removePrefix("https://cobros.example.com")

        val pages = mutableListOf<String>()
        report("cobros creados (uno tras otro)", (1..CHARGES).map { n -> timed { pages += create(n) } })

        val http = WebClient.create("http://localhost:$port")
        for (concurrency in listOf(10, 50, 200)) {
            val times = ConcurrentLinkedQueue<Long>()
            val started = System.nanoTime()
            val statuses = Flux.range(0, REQUESTS).flatMap({ i ->
                Mono.defer {
                    val at = System.nanoTime()
                    http.get().uri(pages[i % pages.size]).exchangeToMono { r -> r.releaseBody().thenReturn(r.statusCode().value()) }.doOnNext { times += (System.nanoTime() - at) / 1_000_000 }
                }
            }, concurrency).collectList().block(Duration.ofMinutes(3))!!
            val seconds = (System.nanoTime() - started) / 1e9
            assertEquals(emptyList(), statuses.filter { it != 200 })
            report("página de pago, $concurrency a la vez, ${(REQUESTS / seconds).toInt()}/s", times.toList())
        }
    }

    private fun timed(block: () -> Unit): Long { val at = System.nanoTime(); block(); return (System.nanoTime() - at) / 1_000_000 }

    private fun report(what: String, millis: List<Long>) {
        val sorted = millis.sorted()
        println("CARGA $what: mediana ${sorted[sorted.size / 2]} ms, p95 ${sorted[sorted.size * 95 / 100]} ms, máx ${sorted.last()} ms")
    }

    companion object {
        private const val CHARGES = 200
        private const val REQUESTS = 5_000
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
