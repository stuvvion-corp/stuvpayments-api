package org.stuvvion.stuvpayments.collections.adapter.web

import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.collections.application.ReportService
import org.stuvvion.stuvpayments.collections.domain.CollectionCalendar
import org.stuvvion.stuvpayments.collections.domain.DailyClose
import org.stuvvion.stuvpayments.collections.domain.PaymentChannel
import org.stuvvion.stuvpayments.collections.domain.PaymentStatus
import org.stuvvion.stuvpayments.shared.adapter.Csv
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner

/** [cutoff] null: el día termina a medianoche. Hora de Ecuador, "HH:mm". */
data class CalendarBody(val cutoff: LocalTime?, val skipWeekends: Boolean, val holidays: Set<LocalDate>)

/** Las fechas son días contables, ambos incluidos, hasta 366. */
@RestController
@RequestMapping("/api/v1")
class ReportController(private val reports: ReportService) {
    @GetMapping("/collection-calendar")
    suspend fun calendar(auth: Authentication): CalendarBody = reports.calendar(auth.organizationId()).view()

    @PutMapping("/collection-calendar")
    suspend fun save(auth: Authentication, @RequestBody b: CalendarBody): CalendarBody =
        reports.saveCalendar(auth.owner(), CollectionCalendar(b.cutoff, b.skipWeekends, b.holidays), auth.name).view()

    @GetMapping("/reports/daily")
    suspend fun daily(auth: Authentication, @RequestParam from: LocalDate, @RequestParam to: LocalDate): List<DailyClose> = reports.daily(auth.organizationId(), from, to)

    @GetMapping("/reports/daily.csv")
    suspend fun dailyCsv(auth: Authentication, @RequestParam from: LocalDate, @RequestParam to: LocalDate): ResponseEntity<Flow<String>> = Csv.file(
        "cierre-$from-$to.csv", listOf("dia_contable", "medio", "pagos", "cobrado", "devoluciones", "devuelto", "pagos_abonados", "neto_abonado"),
        reports.daily(auth.organizationId(), from, to).asFlow().map {
            listOf(it.day, it.channel.label(), it.count, Csv.money(it.grossCents), it.refundCount, Csv.money(it.refundCents), it.settledCount, Csv.money(it.netCents))
        },
    )

    @GetMapping("/reports/payments.csv")
    suspend fun paymentsCsv(auth: Authentication, @RequestParam from: LocalDate, @RequestParam to: LocalDate): ResponseEntity<Flow<String>> = Csv.file(
        "pagos-$from-$to.csv",
        listOf("dia_contable", "fecha_pago", "referencia", "cliente", "correo", "concepto", "medio", "transaccion", "autorizacion_o_recibo", "valor", "iva_porcentaje", "descuentos", "neto", "estado",
            "pago_de_mas", "fecha_abono", "dia_contable_devolucion", "registrado_por"),
        reports.payments(auth.organizationId(), from, to).map { (p, o, reversedOn) ->
            listOf(p.businessDate, p.approvedAt, o.reference, o.payerName, o.payerEmail, o.concept, p.channel.label(), p.providerTx, p.authorizationCode, Csv.money(p.amountCents),
                o.vatPercent.toPlainString().replace('.', ','), p.netCents?.let { Csv.money(p.amountCents - it) }, p.netCents?.let(Csv::money),
                if (p.status == PaymentStatus.APPROVED) "Aprobado" else "Devuelto", if (p.excess) "Sí" else "No", p.settledAt, reversedOn, p.recordedBy)
        },
    )

    private fun CollectionCalendar.view() = CalendarBody(cutoff, skipWeekends, holidays.toSortedSet())
    private fun PaymentChannel.label() = when (this) { PaymentChannel.CARD -> "Tarjeta"; PaymentChannel.CASH -> "Efectivo"; PaymentChannel.TRANSFER -> "Transferencia"; PaymentChannel.OTHER -> "Otro" }
}
