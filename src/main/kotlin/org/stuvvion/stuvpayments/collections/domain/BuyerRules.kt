package org.stuvvion.stuvpayments.collections.domain

import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.collections.api.BuyerIdType
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException

/** Mismas comprobaciones que hace Facturación, para avisar al crear el cobro y no cuando ya está pagado. Un número válido no prueba que exista en el SRI. */
object BuyerRules {
    fun validated(b: Buyer): Buyer {
        val id = b.idNumber.trim().uppercase()
        val ok = when (b.idType) {
            BuyerIdType.CEDULA -> cedula(id)
            BuyerIdType.RUC -> ruc(id)
            else -> id.length in 3..20 && id.all { it in 'A'..'Z' || it in '0'..'9' || it == '-' }
        }
        if (!ok) throw InvalidInputException("buyer.idNumber is not a valid ${b.idType.name}")
        return Buyer(b.idType, id, text(b.name, "buyer.name"), b.address?.trim()?.ifEmpty { null }?.let { text(it, "buyer.address") })
    }

    private fun text(v: String, field: String): String = v.trim().also {
        if (it.isEmpty() || it.length > 300 || it.any { c -> c.isISOControl() }) throw InvalidInputException("$field must have 1-300 characters")
    }

    private fun digits(id: String, length: Int) = id.length == length && id.all { it in '0'..'9' }

    /** Módulo 10. */
    private fun cedula(id: String): Boolean {
        if (!digits(id, 10) || (id.take(2).toInt() !in 1..24 && id.take(2) != "30") || id[2] >= '6') return false
        val sum = (0 until 9).sumOf { i -> (id[i].digitToInt() * if (i % 2 == 0) 2 else 1).let { if (it > 9) it - 9 else it } }
        return (10 - sum % 10) % 10 == id[9].digitToInt()
    }

    private fun ruc(id: String): Boolean = digits(id, 13) && when (id[2]) {
        in '0'..'5' -> cedula(id.take(10)) && id.drop(10).toInt() >= 1
        '6' -> mod11(id, "32765432") && id.drop(9).toInt() >= 1
        '9' -> mod11(id, "432765432") && id.drop(10).toInt() >= 1
        else -> false
    }

    /** El dígito verificador va justo después de los que se ponderan. */
    private fun mod11(id: String, weights: String): Boolean =
        (11 - weights.indices.sumOf { id[it].digitToInt() * weights[it].digitToInt() } % 11) % 11 == id[weights.length].digitToInt()
}
