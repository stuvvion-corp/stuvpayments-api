package org.stuvvion.stuvpayments.points.domain

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Lugar donde se cobra con un QR fijo. [amountCents] null: quien paga escribe el valor.
 * [branch] y [register] pueden ir vacíos (un solo local, sin cajas).
 */
data class CollectionPoint(
    val id: UUID, val organizationId: UUID, val code: String, val name: String, val branch: String, val register: String, val publicToken: String, val concept: String,
    val amountCents: Long?, val vatPercent: BigDecimal, val active: Boolean, val createdAt: Instant, val updatedAt: Instant,
)
