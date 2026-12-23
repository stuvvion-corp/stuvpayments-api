package org.stuvvion.stuvpayments.collections.api

import java.util.UUID

/** Módulo que guarda copias de datos de quien paga. Se llama dentro de la transacción que los elimina del cobro. */
interface PersonalDataHolder {
    /** [complete] false: solo los datos de contacto, porque el resto debe conservarse. */
    suspend fun erase(obligationId: UUID, complete: Boolean)
    /** true si queda algo por resolver con la persona: el cobro no se toca hasta entonces. */
    suspend fun unresolved(obligationId: UUID): Boolean = false
    /** Cobros en los que este módulo guarda [identifier] y que por el cobro mismo no se encontrarían. */
    suspend fun holding(organizationId: UUID, identifier: String): List<UUID> = emptyList()
}
