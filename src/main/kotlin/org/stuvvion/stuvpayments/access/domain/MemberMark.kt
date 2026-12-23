package org.stuvvion.stuvpayments.access.domain

/** Lo que el propietario decide para cada operador. */
enum class MemberMark {
    /** Solo consulta. */ READ_ONLY,
    /** Puede registrar pagos en efectivo o por transferencia. */ CASHIER,
}
