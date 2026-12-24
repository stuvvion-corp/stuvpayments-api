package org.stuvvion.stuvpayments.partners.adapter

import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.partners.application.PartnerBrand
import org.stuvvion.stuvpayments.partners.application.PartnerService
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner

class BrandRequest(val name: String, val color: String, val support: String = "")
class InviteRequest(val label: String)
class JoinRequest(val code: String)

data class BrandResponse(val name: String, val color: String, val support: String, val hasLogo: Boolean)
/** [isPartner]: la organización puede invitar comercios. [partnerName]: a qué socio pertenece como comercio. */
data class PartnerStatus(val isPartner: Boolean, val brand: BrandResponse?, val partnerName: String?, val linkedAt: Instant?)
data class InviteResponse(val code: String, val expiresAt: Instant)
data class MerchantResponse(val id: UUID, val label: String, val name: String, val linkedAt: Instant, val paidCount: Long, val paidCents: Long, val pendingCount: Long, val pendingCents: Long)

@RestController
class PartnerController(private val partners: PartnerService) {
    @GetMapping("/api/v1/partner")
    suspend fun status(auth: Authentication): PartnerStatus {
        val org = auth.organizationId()
        val link = partners.partnerOf(org)
        return PartnerStatus(partners.isPartner(org), if (partners.isPartner(org)) partners.brand(org)?.view() else null, link?.second?.name, link?.first?.linkedAt)
    }

    @PutMapping("/api/v1/partner/brand")
    suspend fun saveBrand(auth: Authentication, @RequestBody b: BrandRequest) = partners.saveBrand(auth.owner(), b.name, b.color, b.support).view()

    @PutMapping("/api/v1/partner/logo", consumes = [MediaType.IMAGE_PNG_VALUE])
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun saveLogo(auth: Authentication, @RequestBody png: ByteArray) = partners.saveLogo(auth.owner(), png)

    @DeleteMapping("/api/v1/partner/logo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun removeLogo(auth: Authentication) = partners.saveLogo(auth.owner(), null)

    @PostMapping("/api/v1/partner/invites")
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun invite(auth: Authentication, @RequestBody b: InviteRequest) = partners.invite(auth.owner(), b.label).let { InviteResponse(it.first, it.second) }

    @GetMapping("/api/v1/partner/merchants")
    suspend fun merchants(auth: Authentication) = partners.merchants(auth.owner())
        .map { MerchantResponse(it.link.merchantId, it.link.label, it.name, it.link.linkedAt, it.paidCount, it.paidCents, it.pendingCount, it.pendingCents) }

    @DeleteMapping("/api/v1/partner/merchants/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun remove(auth: Authentication, @PathVariable id: UUID) = partners.remove(auth.owner(), id)

    @PostMapping("/api/v1/partner-link")
    suspend fun join(auth: Authentication, @RequestBody b: JoinRequest): PartnerStatus {
        partners.join(auth.owner(), b.code)
        return status(auth)
    }

    @DeleteMapping("/api/v1/partner-link")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun leave(auth: Authentication) = partners.leave(auth.owner())

    /** Público: lo muestran las páginas de pago. */
    @GetMapping("/brand/{id}.png")
    suspend fun logo(@PathVariable id: UUID): ResponseEntity<ByteArray> = partners.logo(id)?.let {
        ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic()).header("X-Content-Type-Options", "nosniff").body(it)
    } ?: ResponseEntity.notFound().build()

    private fun PartnerBrand.view() = BrandResponse(name, color, support, hasLogo)
}
