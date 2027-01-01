package org.stuvvion.stuvpayments.accounts.adapter

import java.time.Instant
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.accounts.application.GatewayAccountInput
import org.stuvvion.stuvpayments.accounts.application.GatewayAccountService
import org.stuvvion.stuvpayments.accounts.domain.GatewayAccount
import org.stuvvion.stuvpayments.accounts.domain.GatewayEnvironment
import org.stuvvion.stuvpayments.accounts.domain.GatewayType
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

class NuveiAccountRequest(val displayName: String, val environment: GatewayEnvironment, val appCode: String, val appKey: String?, val enabled: Boolean = true)

/** La clave nunca se devuelve. [callbackUrl] es la dirección que el cliente entrega a Nuvei. */
data class NuveiAccountResponse(
    val displayName: String, val environment: GatewayEnvironment, val appCode: String, val enabled: Boolean, val callbackUrl: String, val updatedAt: Instant,
)

/** Forma anterior de configurar Nuvei; la usa la app hasta que pase a Integraciones. */
@RestController
@RequestMapping("/api/v1/nuvei-account")
class NuveiAccountController(private val accounts: GatewayAccountService, @Value("\${stuvpayments.public-url}") private val publicUrl: String) {

    @GetMapping
    suspend fun get(auth: Authentication): NuveiAccountResponse = (accounts.account(auth.owner(), "nuvei") ?: throw NotFoundException("nuvei account")).view()

    @PutMapping
    suspend fun save(auth: Authentication, @RequestBody body: NuveiAccountRequest): NuveiAccountResponse = accounts.save(
        auth.owner(), GatewayType.NUVEI, GatewayAccountInput(body.displayName, body.environment, mapOf("appCode" to body.appCode, "appKey" to body.appKey), body.enabled),
    ).view()

    private fun GatewayAccount.view() = NuveiAccountResponse(displayName, environment, publicKey, enabled, "${publicUrl.trimEnd('/')}/webhooks/nuvei/$id", updatedAt)
}
