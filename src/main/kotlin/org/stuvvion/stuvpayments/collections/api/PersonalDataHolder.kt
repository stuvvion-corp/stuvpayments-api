package org.stuvvion.stuvpayments.collections.api

import java.util.UUID

/** Registros de un módulo que no cuelgan de un cobro: cuántos se eliminan y cuántos deben conservarse todavía. */
data class OwnRecords(val erased: Int = 0, val retained: Int = 0)

/** Módulo que guarda copias de datos de quien paga. Se llama dentro de la transacción que los elimina del cobro. */
interface PersonalDataHolder {
    /** [complete] false: solo los datos de contacto, porque el resto debe conservarse. */
    suspend fun erase(obligationId: UUID, complete: Boolean)
    /** true si queda algo por resolver con la persona: el cobro no se toca hasta entonces. */
    suspend fun unresolved(obligationId: UUID): Boolean = false
    /** Cobros en los que este módulo guarda [identifier] y que por el cobro mismo no se encontrarían. */
    suspend fun holding(organizationId: UUID, identifier: String): List<UUID> = emptyList()
    /** Datos de [identifier] que no son de un cobro. Con [execute] false solo los cuenta. */
    suspend fun eraseOwn(organizationId: UUID, identifier: String, execute: Boolean): OwnRecords = OwnRecords()
    /** Elimina lo que ya cumplió su plazo de conservación. */
    suspend fun eraseExpired() {}
}
