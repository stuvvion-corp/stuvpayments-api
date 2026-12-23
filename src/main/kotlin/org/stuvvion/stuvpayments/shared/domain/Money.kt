package org.stuvvion.stuvpayments.shared.domain

import java.math.BigDecimal

/** El dinero se guarda en centavos de USD, nunca en coma flotante. */
object Money {
    fun decimal(cents: Long): BigDecimal = BigDecimal.valueOf(cents, 2)

    /** null si no es un número o tiene más de dos decimales significativos. */
    fun cents(value: String): Long? = value.trim().toBigDecimalOrNull()?.let { runCatching { it.movePointRight(2).longValueExact() }.getOrNull() }
}
