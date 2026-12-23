package org.stuvvion.stuvpayments.support

import io.r2dbc.spi.ConnectionFactories
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.ConnectionFactoryOptions
import java.net.URI
import java.util.UUID
import java.sql.DriverManager
import org.flywaydb.core.Flyway
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/**
 * PostgreSQL para pruebas de integración. Por defecto levanta un contenedor (Testcontainers, requiere Docker).
 * Con `IT_JDBC_URL` (+ `IT_DB_USER`/`IT_DB_PASSWORD`) usa una instancia existente: cada prueba crea su propia base de datos
 * desechable, así que nunca toca datos ajenos. Útil en CI sin Docker-in-Docker.
 */
class TestDatabase private constructor(val jdbcUrl: String, val user: String, val password: String, private val container: PostgreSQLContainer?) {

    private val uri = URI(jdbcUrl.removePrefix("jdbc:").substringBefore('?'))
    val host: String get() = uri.host
    val port: Int get() = if (uri.port > 0) uri.port else 5432
    val database: String get() = uri.path.trimStart('/')

    val connectionFactory: ConnectionFactory by lazy {
        ConnectionFactories.get(
            ConnectionFactoryOptions.builder().option(ConnectionFactoryOptions.DRIVER, "postgresql")
                .option(ConnectionFactoryOptions.HOST, host).option(ConnectionFactoryOptions.PORT, port)
                .option(ConnectionFactoryOptions.DATABASE, database).option(ConnectionFactoryOptions.USER, user)
                .option(ConnectionFactoryOptions.PASSWORD, password).build(),
        )
    }

    fun migrate(): TestDatabase = apply { Flyway.configure().dataSource(jdbcUrl, user, password).load().migrate() }

    companion object {
        /** [image] solo aplica al contenedor; con `IT_JDBC_URL` manda la versión de esa instancia. */
        fun start(image: String = "postgres:17-alpine"): TestDatabase {
            val external = System.getenv("IT_JDBC_URL")
            if (external.isNullOrBlank()) {
                val pg = PostgreSQLContainer(DockerImageName.parse(image)).apply { start() }
                return TestDatabase(pg.jdbcUrl, pg.username, pg.password, pg)
            }
            val user = System.getenv("IT_DB_USER") ?: "postgres"
            val password = System.getenv("IT_DB_PASSWORD") ?: ""
            val name = "it_" + UUID.randomUUID().toString().replace("-", "")
            DriverManager.getConnection(external, user, password).use { it.createStatement().execute("CREATE DATABASE $name") }
            val base = external.substringBeforeLast('/')
            return TestDatabase("$base/$name", user, password, null)
        }
    }
}
