package org.stuvvion.stuvpayments.accounts.adapter

import java.time.Instant
import java.util.UUID
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.accounts.application.GatewayAccountInput
import org.stuvvion.stuvpayments.accounts.application.GatewayAccountService
import org.stuvvion.stuvpayments.accounts.domain.GatewayEnvironment
import org.stuvvion.stuvpayments.accounts.domain.GatewayType
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

/** [hidden]: no se muestra al escribirlo ni se devuelve; vacío al guardar conserva el guardado. */
data class FieldResponse(val name: String, val label: String, val hidden: Boolean, val hint: String, val value: String)

/** [callbackUrl] es la dirección de avisos que el cliente registra en la pasarela. */
data class IntegrationResponse(
    val provider: String, val name: String, val description: String, val configured: Boolean, val enabled: Boolean, val displayName: String,
    val environment: GatewayEnvironment, val callbackUrl: String, val updatedAt: Instant?, val fields: List<FieldResponse>,
)

class IntegrationRequest(val displayName: String, val environment: GatewayEnvironment, val values: Map<String, String?> = emptyMap(), val enabled: Boolean = true)

/**
 * Módulo Integraciones: las pasarelas de pago que el dueño puede conectar con sus propias credenciales. Las rutas `service` son para el
 * módulo Integraciones de otro producto (StuvCommerce), que comprueba el rol del usuario y su catálogo antes de llamar.
 */
@RestController
@RequestMapping("/api/v1")
class IntegrationController(
    private val accounts: GatewayAccountService, private val catalog: ManagementCatalog, @Value("\${stuvpayments.public-url}") private val publicUrl: String,
) {
    @GetMapping("/integrations")
    suspend fun list(auth: Authentication): List<IntegrationResponse> {
        val org = auth.owner()
        val allowed = catalog.allowed(org)
        val mine = accounts.accounts(org).associateBy { it.provider }
        // Lo ya configurado se sigue viendo aunque se retire del catálogo: si no, no se podría apagar.
        return GatewayType.ALL.filter { allowed == null || it.catalogKey in allowed || it.provider in mine }.map { view(org, it) }
    }

    @PutMapping("/integrations/{provider}")
    suspend fun save(auth: Authentication, @PathVariable provider: String, @RequestBody body: IntegrationRequest): IntegrationResponse {
        val org = auth.owner()
        val type = GatewayType.of(provider) ?: throw NotFoundException("integration")
        if (accounts.account(org, provider) == null && catalog.allowed(org)?.contains(type.catalogKey) == false) throw NotFoundException("integration")
        accounts.save(org, type, GatewayAccountInput(body.displayName, body.environment, body.values, body.enabled))
        return view(org, type)
    }

    @GetMapping("/service/organizations/{organizationId}/integrations")
    suspend fun serviceList(@PathVariable organizationId: UUID): List<IntegrationResponse> = GatewayType.ALL.map { view(organizationId, it) }

    @PutMapping("/service/organizations/{organizationId}/integrations/{provider}")
    suspend fun serviceSave(@PathVariable organizationId: UUID, @PathVariable provider: String, @RequestBody body: IntegrationRequest): IntegrationResponse {
        val type = GatewayType.of(provider) ?: throw NotFoundException("integration")
        accounts.save(organizationId, type, GatewayAccountInput(body.displayName, body.environment, body.values, body.enabled))
        return view(organizationId, type)
    }

    private suspend fun view(org: UUID, type: GatewayType): IntegrationResponse {
        val account = accounts.account(org, type.provider)
        val visible = account?.let(accounts::visibleValues).orEmpty()
        val id = account?.id ?: accounts.idFor(org, type.provider)
        return IntegrationResponse(
            type.provider, type.name, type.description, account != null, account?.enabled == true, account?.displayName.orEmpty(),
            account?.environment ?: GatewayEnvironment.TEST, "${publicUrl.trimEnd('/')}/webhooks/${type.provider}/$id", account?.updatedAt,
            type.fields.map { FieldResponse(it.name, it.label, it.hidden, it.hint, visible[it.name].orEmpty()) },
        )
    }
}
