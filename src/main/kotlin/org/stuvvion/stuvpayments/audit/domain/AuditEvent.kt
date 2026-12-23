package org.stuvvion.stuvpayments.audit.domain

import java.time.Instant
import java.util.UUID

/** [action]: método y ruta, con `{id}` en lugar de cada identificador. [target]: la dirección completa. [status]: respuesta HTTP. Nunca incluye el contenido enviado. */
data class AuditEvent(
    val id: Long, val organizationId: UUID, val at: Instant, val actor: String, val email: String?, val ip: String, val action: String, val target: String, val status: Int,
)
