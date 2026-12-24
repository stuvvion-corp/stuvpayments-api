package org.stuvvion.stuvpayments.shared.domain

/** Lee un CSV con cabecera. Separador `;` (Excel en español) o `,`; admite campos entre comillas. Las filas conservan su número de línea. */
object CsvTable {
    class Row(val line: Int, private val cells: Map<String, String>) {
        operator fun get(column: String) = cells[column].orEmpty()
    }

    /** [required] deben estar; las demás columnas de [optional] pueden faltar. */
    fun parse(text: String, required: List<String>, optional: List<String>, maxRows: Int): Pair<Char, List<Row>> {
        val lines = text.removePrefix("\uFEFF").lines().withIndex().filter { it.value.isNotBlank() }
        val header = lines.firstOrNull()?.value ?: throw InvalidInputException("file is empty")
        val separator = if (';' in header) ';' else ','
        val columns = split(header, separator).map { it.trim().lowercase() }
        if (!columns.containsAll(required) || columns.any { it !in required && it !in optional } || columns.toSet().size != columns.size)
            throw InvalidInputException("header must be ${required.joinToString(separator.toString())} (optional: ${optional.joinToString()})")
        val rows = lines.drop(1)
        if (rows.isEmpty() || rows.size > maxRows) throw InvalidInputException("file must have 1-$maxRows rows")
        return separator to rows.map { (index, line) ->
            val cells = split(line, separator)
            if (cells.size != columns.size) throw InvalidInputException("line ${index + 1}: expected ${columns.size} columns")
            Row(index + 1, columns.zip(cells.map { it.trim() }).toMap())
        }
    }

    /** "12.50" siempre; "12,50" solo si el separador es `;`. null si no es un importe. */
    fun cents(value: String, separator: Char): Long? = Money.cents(if (separator == ';' && '.' !in value) value.replace(',', '.') else value)

    private fun split(line: String, separator: Char): List<String> {
        val out = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && line.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                c == '"' && (quoted || cell.isBlank()) -> quoted = !quoted
                c == separator && !quoted -> { out += cell.toString(); cell.clear() }
                else -> cell.append(c)
            }
            i++
        }
        out += cell.toString()
        return out
    }
}
