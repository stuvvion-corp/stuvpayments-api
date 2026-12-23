package org.stuvvion.stuvpayments.access.domain

import java.time.Instant
import java.util.UUID

/** Clave para que otro sistema de la organización use la API. [prefix] permite reconocerla; la clave completa no se guarda. */
data class ApiKey(val id: UUID, val organizationId: UUID, val name: String, val prefix: String, val createdBy: String, val createdAt: Instant, val revokedAt: Instant?, val canRecordPayments: Boolean = false)
