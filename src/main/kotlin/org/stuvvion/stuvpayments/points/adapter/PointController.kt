package org.stuvvion.stuvpayments.points.adapter

import java.math.BigDecimal
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.points.application.PointData
import org.stuvvion.stuvpayments.points.application.PointService
import org.stuvvion.stuvpayments.points.domain.CollectionPoint
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner

/** [amountCents] null: quien paga escribe el valor. [code] solo se usa al crear. */
class PointRequest(
    val code: String = "", val name: String, val branch: String = "", val register: String = "", val concept: String, val amountCents: Long? = null,
    val vatPercent: BigDecimal, val active: Boolean = true,
)

/** [url]: lo que va dentro del QR. */
data class PointResponse(
    val id: UUID, val code: String, val name: String, val branch: String, val register: String, val concept: String, val amountCents: Long?, val vatPercent: BigDecimal,
    val active: Boolean, val url: String,
)

@RestController
@RequestMapping("/api/v1/collection-points")
class PointController(private val points: PointService) {
    @GetMapping
    suspend fun list(auth: Authentication): List<PointResponse> = points.list(auth.organizationId()).map { it.view() }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun create(auth: Authentication, @RequestBody b: PointRequest): PointResponse = points.create(auth.owner(), b.code, b.data()).view()

    @PutMapping("/{id}")
    suspend fun update(auth: Authentication, @PathVariable id: UUID, @RequestBody b: PointRequest): PointResponse = points.update(auth.owner(), id, b.data()).view()

    private fun PointRequest.data() = PointData(name, branch, register, concept, amountCents, vatPercent, active)
    private fun CollectionPoint.view() = PointResponse(id, code, name, branch, register, concept, amountCents, vatPercent, active, points.url(this))
}
