package org.stuvvion.stuvpayments.settlements.domain

import java.time.LocalDate
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.Money

data class SettlementRow(val number: Int, val providerTx: String, val grossCents: Long, val netCents: Long, val paidOn: LocalDate)

/**
 * Formato propio, en CSV: `transaccion,bruto,neto,fecha`, con fecha AAAA-MM-DD. Admite `;` como separador y entonces también coma decimal, como lo exporta Excel en español.
 * Nuvei no documenta un formato de liquidación: el archivo que entregue se adapta a este. Un error en cualquier línea rechaza todo el archivo.
 */
object SettlementFile {
    const val MAX_ROWS = 5_000
    private val HEADER = listOf("transaccion", "bruto", "neto", "fecha")
    private val TX = Regex("^[A-Za-z0-9_-]{1,64}$")

    fun parse(text: String): List<SettlementRow> {
        val lines = text.removePrefix("\uFEFF").lines().withIndex().filter { it.value.isNotBlank() }
        val header = lines.firstOrNull()?.value ?: throw InvalidInputException("file is empty")
        val separator = if (';' in header) ';' else ','
        if (header.split(separator).map { it.trim().lowercase() } != HEADER) throw InvalidInputException("header must be ${HEADER.joinToString(",")}")
        val rows = lines.drop(1)
        if (rows.isEmpty() || rows.size > MAX_ROWS) throw InvalidInputException("file must have 1-$MAX_ROWS rows")
        return rows.map { (index, line) ->
            val n = index + 1
            fun bad(what: String): Nothing = throw InvalidInputException("line $n: $what")
            val f = line.split(separator).map { it.trim() }
            if (f.size != 4) bad("expected 4 columns")
            fun cents(v: String) = Money.cents(if (separator == ';' && '.' !in v) v.replace(',', '.') else v) ?: bad("invalid amount")
            if (!TX.matches(f[0])) bad("invalid transaction")
            val gross = cents(f[1])
            val net = cents(f[2])
            if (gross <= 0 || net !in 0..gross) bad("amounts must satisfy 0 <= neto <= bruto")
            SettlementRow(n, f[0], gross, net, runCatching { LocalDate.parse(f[3]) }.getOrNull() ?: bad("invalid date"))
        }
    }
}
