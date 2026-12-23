package org.stuvvion.stuvpayments.accounts.adapter

import java.time.Instant
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.accounts.application.NuveiAccountInput
import org.stuvvion.stuvpayments.accounts.application.NuveiAccountService
import org.stuvvion.stuvpayments.accounts.domain.NuveiAccount
import org.stuvvion.stuvpayments.accounts.domain.NuveiEnvironment
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

class NuveiAccountRequest(val displayName: String, val environment: NuveiEnvironment, val appCode: String, val appKey: String?, val enabled: Boolean = true)

/** La clave nunca se devuelve. [callbackUrl] es la dirección que el cliente entrega a Nuvei. */
data class NuveiAccountResponse(
    val displayName: String, val environment: NuveiEnvironment, val appCode: String, val enabled: Boolean, val callbackUrl: String, val updatedAt: Instant,
)

@RestController
@RequestMapping("/api/v1/nuvei-account")
class NuveiAccountController(private val accounts: NuveiAccountService, @Value("\${stuvpayments.public-url}") private val publicUrl: String) {

    @GetMapping
    suspend fun get(auth: Authentication): NuveiAccountResponse = (accounts.account(auth.owner()) ?: throw NotFoundException("nuvei account")).view()

    @PutMapping
    suspend fun save(auth: Authentication, @RequestBody body: NuveiAccountRequest): NuveiAccountResponse =
        accounts.save(auth.owner(), NuveiAccountInput(body.displayName, body.environment, body.appCode, body.appKey, body.enabled)).view()

    private fun NuveiAccount.view() = NuveiAccountResponse(displayName, environment, appCode, enabled, "${publicUrl.trimEnd('/')}/webhooks/nuvei/$id", updatedAt)
}
