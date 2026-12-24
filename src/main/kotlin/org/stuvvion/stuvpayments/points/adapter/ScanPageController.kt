package org.stuvvion.stuvpayments.points.adapter

import java.math.BigDecimal
import java.net.URI
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.util.MultiValueMap
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.awaitFormData
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.collections.api.BuyerIdType
import org.stuvvion.stuvpayments.points.application.PointService
import org.stuvvion.stuvpayments.points.application.PointView
import org.stuvvion.stuvpayments.points.application.ScanInput
import org.stuvvion.stuvpayments.shared.adapter.PublicPage
import org.stuvvion.stuvpayments.shared.adapter.PublicPage.esc
import org.stuvvion.stuvpayments.shared.application.Brands
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.Money
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

/** Lo que abre el QR de un punto de cobro. Crea el cobro y manda a su página de pago, donde se ve el valor antes de pagar. */
@RestController
class ScanPageController(private val points: PointService, private val brands: Brands) {
    @GetMapping("/q/{token}")
    suspend fun page(@PathVariable token: String): ResponseEntity<String> = try {
        PublicPage.html(HttpStatus.OK, render(points.view(token), null, null))
    } catch (_: NotFoundException) { missing() }

    @PostMapping("/q/{token}")
    suspend fun submit(@PathVariable token: String, exchange: ServerWebExchange): ResponseEntity<String> {
        val view = try { points.view(token) } catch (_: NotFoundException) { return missing() }
        val form = exchange.awaitFormData()
        fun field(name: String) = form.getFirst(name).orEmpty().trim()
        return try {
            val idNumber = field("idNumber")
            val buyer = if (idNumber.isEmpty()) null
                else Buyer(BuyerIdType.entries.find { it.name == field("idType") } ?: throw InvalidInputException("buyer.idType"), idNumber, field("payerName"), field("address"))
            val amount = if (view.point.amountCents == null) cents(field("amount")) else null
            val opened = points.scan(token, ScanInput(field("nonce"), field("payerName"), field("payerEmail"), field("concept"), amount, buyer))
            ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create("/p/${opened.publicToken}")).header("Referrer-Policy", "no-referrer").header("Cache-Control", "no-store").build()
        } catch (e: InvalidInputException) {
            PublicPage.html(HttpStatus.BAD_REQUEST, render(view, problem(e.message.orEmpty()), form))
        } catch (_: ConflictException) {
            PublicPage.html(HttpStatus.CONFLICT, render(view, "No se pudo crear el cobro. Vuelve a enviar el formulario en unos minutos.", form))
        }
    }

    private fun missing() = PublicPage.html(HttpStatus.NOT_FOUND, PublicPage.layout("QR no disponible", "<h1>QR no disponible</h1><p>Pide en el local otro medio de pago.</p>"))

    private fun cents(text: String): Long = if (AMOUNT.matches(text)) BigDecimal(text.replace(',', '.')).movePointRight(2).longValueExact() else throw InvalidInputException("amount")

    private fun problem(message: String) = when {
        message.startsWith("amount") -> "Escribe el valor, por ejemplo 12.50."
        message.startsWith("payerEmail") -> "Revisa tu correo."
        message.startsWith("buyer is required") -> "Escribe tu número de identificación."
        message.startsWith("buyer") -> "Revisa tu identificación."
        message.startsWith("payerName") -> "Escribe tu nombre."
        message.startsWith("concept") -> "Revisa el detalle del pago."
        else -> "Revisa los datos y vuelve a enviar."
    }

    private suspend fun render(v: PointView, warning: String?, form: MultiValueMap<String, String>?): String {
        val p = v.point
        fun old(name: String) = form?.getFirst(name).orEmpty().esc()
        val place = listOf(p.name, p.branch, p.register).filter { it.isNotEmpty() }.joinToString(" · ")
        val amount = p.amountCents?.let { "<h1>US$ ${Money.decimal(it).toPlainString()}</h1>" }
        val amountField = if (amount != null) "" else """<label>Valor en US$<input name="amount" inputmode="decimal" value="${old("amount")}" maxlength="10" required></label>"""
        val required = if (v.requiresBuyer) " required" else ""
        val types = listOf("CEDULA" to "Cédula", "RUC" to "RUC", "PASSPORT" to "Pasaporte", "FOREIGN" to "Identificación del exterior")
            .joinToString("") { (value, label) -> """<option value="$value"${if (old("idType") == value) " selected" else ""}>$label</option>""" }
        val body = if (!v.enabled) """<p class="warning" role="alert">Este local todavía no recibe pagos con tarjeta.</p>""" else """${warning?.let { """<p class="warning" role="alert">${it.esc()}</p>""" }.orEmpty()}
            <form method="post"><input type="hidden" name="nonce" value="${points.nonce().esc()}">$amountField
            <label>Detalle<input name="concept" maxlength="200" placeholder="${p.concept.esc()}" value="${old("concept")}"></label>
            <label>Tu nombre<input name="payerName" maxlength="100" autocomplete="name" value="${old("payerName")}" required></label>
            <label>Tu correo<input type="email" name="payerEmail" maxlength="250" autocomplete="email" value="${old("payerEmail")}" required></label>
            <label>Tipo de identificación${if (v.requiresBuyer) "" else " (opcional, para la factura)"}<select name="idType">$types</select></label>
            <label>Número de identificación<input name="idNumber" maxlength="20" value="${old("idNumber")}"$required></label>
            <p class="note">${v.merchant.esc()} usará estos datos para cobrarte y emitir tu comprobante. En el siguiente paso verás el valor antes de pagar.</p><button>Continuar</button></form>"""
        return PublicPage.layout("Pago a ${v.merchant}", """<p class="merchant">${v.merchant.esc()}</p><p class="note">${place.esc()}</p>${amount ?: "<h1>Pagar</h1>"}$body${PublicPage.privacy(v.privacyUrl)}""", brands.of(p.organizationId))
    }

    private companion object { val AMOUNT = Regex("^\\d{1,7}([.,]\\d{1,2})?$") }
}
