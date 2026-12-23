package org.stuvvion.stuvpayments.collections.api

import java.util.UUID

/** Módulo que guarda copias de datos de quien paga. Se llama dentro de la transacción que los elimina del cobro. */
interface PersonalDataHolder {
    /** [complete] false: solo los datos de contacto, porque el resto debe conservarse. */
    suspend fun erase(obligationId: UUID, complete: Boolean)
}
