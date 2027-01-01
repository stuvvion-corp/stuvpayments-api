package org.stuvvion.stuvpayments.config

import java.util.UUID
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.annotation.Order
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity
import org.springframework.security.config.web.server.SecurityWebFiltersOrder
import org.springframework.security.config.web.server.ServerHttpSecurity
import org.springframework.security.core.userdetails.MapReactiveUserDetailsService
import org.springframework.security.core.userdetails.User
import org.springframework.security.authentication.UserDetailsRepositoryReactiveAuthenticationManager
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder
import org.springframework.security.web.server.SecurityWebFilterChain
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers
import org.springframework.web.cors.CorsConfiguration
import org.springframework.web.cors.reactive.CorsConfigurationSource
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource
import org.stuvvion.stuvpayments.access.adapter.ApiKeyFilter
import org.stuvvion.stuvpayments.access.application.ApiKeyService

/**
 * Dos cadenas además de la de métricas:
 *  - rutas /api → JWT de cliente emitido por Management (se valida con su JWKS, sin secreto compartido) o clave de API de la organización.
 *  - resto     → solo salud, página de pago y avisos firmados de Nuvei; todo lo demás denegado.
 */
@Configuration
@EnableWebFluxSecurity
class SecurityConfig {

    @Bean @Order(0)
    fun metricsChain(
        http: ServerHttpSecurity,
        @Value("\${stuvpayments.metrics.username:prometheus}") username: String,
        @Value("\${stuvpayments.metrics.password:}") password: String,
    ): SecurityWebFilterChain {
        val encoder = BCryptPasswordEncoder()
        val users = MapReactiveUserDetailsService(User.withUsername(username).password(encoder.encode(password.ifBlank { UUID.randomUUID().toString() })).roles("METRICS").build())
        val manager = UserDetailsRepositoryReactiveAuthenticationManager(users).apply { setPasswordEncoder(encoder) }
        return http.securityMatcher(ServerWebExchangeMatchers.pathMatchers("/actuator/prometheus"))
            .csrf { it.disable() }.formLogin { it.disable() }.logout { it.disable() }
            .authenticationManager(manager).httpBasic { }
            .authorizeExchange { it.anyExchange().hasRole("METRICS") }.build()
    }

    /** Llamadas de otros productos de STUVVION: solo cuentas de servicio de Management con el permiso `payments:charge`. */
    @Bean @Order(1)
    fun serviceChain(
        http: ServerHttpSecurity,
        @Value("\${stuvpayments.security.jwks-uri}") jwksUri: String,
        @Value("\${stuvpayments.security.service-issuer}") issuer: String,
        @Value("\${stuvpayments.security.service-audience}") audience: String,
    ): SecurityWebFilterChain {
        val decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwksUri).build()
        val claims = OAuth2TokenValidator<Jwt> { jwt ->
            if (jwt.audience?.contains(audience) == true && jwt.getClaimAsString("actor_type") == "SERVICE") OAuth2TokenValidatorResult.success()
            else OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "wrong audience or actor", null))
        }
        decoder.setJwtValidator(DelegatingOAuth2TokenValidator(JwtValidators.createDefaultWithIssuer(issuer), claims))
        return http.securityMatcher(ServerWebExchangeMatchers.pathMatchers("/api/v1/service/**"))
            .csrf { it.disable() }.formLogin { it.disable() }.httpBasic { it.disable() }.logout { it.disable() }
            .oauth2ResourceServer { rs -> rs.jwt { it.jwtDecoder(decoder) } }
            .authorizeExchange { it.anyExchange().hasAuthority("SCOPE_payments:charge") }.build()
    }

    @Bean @Order(2)
    fun apiChain(http: ServerHttpSecurity, decoder: ReactiveJwtDecoder, keys: ApiKeyService, @Value("\${stuvpayments.cors.allowed-origins:}") origins: List<String>): SecurityWebFilterChain {
        // Para la web del panel, que se sirve desde otro origen. Sin cookies: solo Bearer.
        val cors = CorsConfiguration().apply {
            allowedOrigins = origins.filter { it.isNotBlank() }
            allowedMethods = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
            allowedHeaders = listOf("Authorization", "Content-Type", "Idempotency-Key", "X-Correlation-Id")
            maxAge = 600
        }
        val source: CorsConfigurationSource = UrlBasedCorsConfigurationSource().apply { registerCorsConfiguration("/api/**", cors) }
        return http.securityMatcher(ServerWebExchangeMatchers.pathMatchers("/api/**"))
            .csrf { it.disable() }.formLogin { it.disable() }.httpBasic { it.disable() }.logout { it.disable() }
            .cors { it.configurationSource(source) }
            .addFilterBefore(ApiKeyFilter(keys), SecurityWebFiltersOrder.AUTHENTICATION)
            .oauth2ResourceServer { rs -> rs.jwt { it.jwtDecoder(decoder) } }
            .authorizeExchange { it.pathMatchers(HttpMethod.OPTIONS).permitAll().anyExchange().authenticated() }.build()
    }

    /** La web del panel pide el logotipo del socio desde su propio dominio. */
    private fun brandCors(origins: List<String>): CorsConfigurationSource = UrlBasedCorsConfigurationSource().apply {
        registerCorsConfiguration("/brand/**", CorsConfiguration().apply {
            allowedOrigins = origins.filter { it.isNotBlank() }
            allowedMethods = listOf("GET")
            allowedHeaders = listOf("X-Correlation-Id")
            maxAge = 600
        })
    }

    /**
     * El contrato OpenAPI y Swagger UI solo existen si `API_DOCS_ENABLED=true` (springdoc responde 404 si no); aquí solo se deja de
     * bloquearlos para que esa opción funcione en desarrollo y staging. En producción sigue desactivado por defecto.
     */
    @Bean @Order(3)
    fun defaultChain(http: ServerHttpSecurity, @Value("\${stuvpayments.cors.allowed-origins:}") origins: List<String>): SecurityWebFilterChain =
        http.cors { it.configurationSource(brandCors(origins)) }
            .csrf { it.disable() }.formLogin { it.disable() }.httpBasic { it.disable() }.logout { it.disable() }
            .authorizeExchange {
                it.pathMatchers("/actuator/health", "/actuator/health/**").permitAll()
                    .pathMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**", "/webjars/**").permitAll()
                    .pathMatchers("/q/*").permitAll() // QR de un punto de cobro
                    .pathMatchers(HttpMethod.GET, "/brand/*").permitAll() // logotipo de un socio
                    .pathMatchers("/p/*", "/p/*/reclamo").permitAll() // página de pago y sus reclamos: el token de la dirección no se puede adivinar
                    .pathMatchers(HttpMethod.POST, "/webhooks/*/*").permitAll() // la autenticidad la da la firma del aviso
                    .anyExchange().denyAll()
            }.build()

    /** Valida firma (JWKS de Management), caducidad e issuer; exige `org_id` UUID y `role`. No acepta tokens de administradores ni de cuentas de servicio (issuer distinto). */
    @Bean
    fun tenantJwtDecoder(@Value("\${stuvpayments.security.jwks-uri}") jwksUri: String, @Value("\${stuvpayments.security.tenant-issuer:stuvvion-management-tenant}") issuer: String): ReactiveJwtDecoder {
        val decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwksUri).build()
        val claims = OAuth2TokenValidator<Jwt> { jwt ->
            val org = jwt.getClaimAsString("org_id")
            val ok = org != null && runCatching { UUID.fromString(org) }.isSuccess && !jwt.getClaimAsString("role").isNullOrBlank()
            if (ok) OAuth2TokenValidatorResult.success() else OAuth2TokenValidatorResult.failure(OAuth2Error("invalid_token", "missing organization or role", null))
        }
        decoder.setJwtValidator(DelegatingOAuth2TokenValidator(JwtValidators.createDefaultWithIssuer(issuer), claims))
        return decoder
    }
}
