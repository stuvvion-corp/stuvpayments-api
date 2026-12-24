package org.stuvvion.stuvpayments.shared.application

import java.util.UUID

/** Marca con la que se muestran las páginas de pago de un comercio. [logoPath]: ruta en este mismo sitio, o null. */
data class Brand(val name: String, val color: String, val support: String, val logoPath: String?)

fun interface Brands {
    /** null: el comercio no tiene socio y se usa la apariencia normal. */
    suspend fun of(merchantOrganizationId: UUID): Brand?
}
