package org.stuvvion.stuvpayments.shared.adapter

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.Money

/** CSV para Excel en español: separador `;`, coma decimal y marca UTF-8. Se envía fila a fila, sin guardar el archivo en memoria. */
object Csv {
    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    fun file(name: String, header: List<String>, rows: Flow<List<Any?>>): ResponseEntity<Flow<String>> = ResponseEntity.ok()
        .contentType(MediaType("text", "csv", StandardCharsets.UTF_8)).header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$name\"").header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(rows.map(::line).onStart { emit("\uFEFF" + line(header)) })

    fun money(cents: Long): String = Money.decimal(cents).toPlainString().replace('.', ',')

    internal fun line(cells: List<Any?>): String = cells.joinToString(";", postfix = "\r\n") { cell(it) }

    private fun cell(value: Any?): String = when (value) {
        null -> ""
        is Instant -> TIME.format(EcuadorTime.local(value))
        is String -> quoted(value)
        else -> value.toString()
    }

    /** Un texto que empieza como una fórmula se abriría como tal en Excel: se le antepone un apóstrofo. */
    private fun quoted(v: String): String {
        val safe = if (v.isNotEmpty() && v[0] in "=+-@\t\r" && !AMOUNT.matches(v)) "'$v" else v
        return if (safe.any { it in ";\"\r\n" }) "\"${safe.replace("\"", "\"\"")}\"" else safe
    }

    private val AMOUNT = Regex("^-?\\d+,\\d{2}$")
}
