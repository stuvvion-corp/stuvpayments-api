package org.stuvvion.stuvpayments.collections.adapter.web

import java.net.URI
import java.time.format.DateTimeFormatter
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.HtmlUtils
import org.stuvvion.stuvpayments.collections.application.PayerView
import org.stuvvion.stuvpayments.collections.application.PaymentLinkService
import org.stuvvion.stuvpayments.collections.domain.ObligationStatus
import org.stuvvion.stuvpayments.collections.domain.Payment
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.Money
import org.stuvvion.stuvpayments.shared.domain.NotFoundException
import org.stuvvion.stuvpayments.shared.domain.ProviderException

/**
 * Página que ve quien paga. Abrirla no tiene efectos (WhatsApp y los correos la abren para la vista previa); el enlace de Nuvei se pide al pulsar "Pagar".
 * Volver de Nuvei a esta página no confirma nada: el estado cambia solo con el aviso firmado.
 */
@RestController
class PayerPageController(private val links: PaymentLinkService) {

    @GetMapping("/p/{token}")
    suspend fun page(@PathVariable token: String): ResponseEntity<String> = try {
        html(HttpStatus.OK, render(links.view(token), null))
    } catch (_: NotFoundException) {
        missing()
    }

    @PostMapping("/p/{token}")
    suspend fun pay(@PathVariable token: String): ResponseEntity<String> = try {
        ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create(links.checkout(token))).header("Referrer-Policy", "no-referrer").header("Cache-Control", "no-store").build()
    } catch (_: NotFoundException) {
        missing()
    } catch (_: ConflictException) {
        html(HttpStatus.CONFLICT, render(links.view(token), "Ahora no se puede iniciar el pago. Si acabas de pagar, espera unos minutos y vuelve a abrir esta página."))
    } catch (_: ProviderException) {
        html(HttpStatus.BAD_GATEWAY, render(links.view(token), "La pasarela de pago no responde. No se ha cobrado nada; inténtalo de nuevo en unos minutos."))
    }

    private fun missing() = html(HttpStatus.NOT_FOUND, layout("Cobro no encontrado", "<h1>Cobro no encontrado</h1><p>Revisa que el enlace esté completo.</p>"))

    private fun render(v: PayerView, warning: String?): String {
        val o = v.obligation
        val state = when (o.status) {
            ObligationStatus.PENDING -> """<form method="post"><button>Pagar con tarjeta</button></form>
                <p class="note">Pagas en la página segura de Nuvei. Si ya pagaste, la confirmación puede tardar unos minutos: no pagues de nuevo.</p>"""
            ObligationStatus.PAID -> """<p class="state">Pago recibido. Gracias.</p>${v.payment?.let(::proof).orEmpty()}"""
            ObligationStatus.CANCELLED -> """<p class="state">Este cobro fue anulado. No tienes que pagarlo.</p>"""
            ObligationStatus.REFUNDED -> """<p class="state">Este pago fue devuelto.</p>"""
        }
        val due = o.dueDate?.let { "<dt>Vence</dt><dd>${it.format(DATE)}</dd>" }.orEmpty()
        return layout("Pago a ${v.merchant}", """<p class="merchant">${v.merchant.esc()}</p><h1>US$ ${Money.decimal(o.amountCents).toPlainString()}</h1>
            <dl><dt>Concepto</dt><dd>${o.concept.esc()}</dd><dt>Referencia</dt><dd>${o.reference.esc()}</dd>$due</dl>
            ${warning?.let { """<p class="warning" role="alert">${it.esc()}</p>""" }.orEmpty()}$state""")
    }

    /** Datos para que quien pagó guarde o imprima su comprobante desde el navegador. */
    private fun proof(p: Payment) = """<dl><dt>Fecha</dt><dd>${EcuadorTime.local(p.approvedAt).format(DATE_TIME)}</dd><dt>Transacción</dt><dd>${p.providerTx.esc()}</dd>
        ${p.authorizationCode?.let { "<dt>Autorización o recibo</dt><dd>${it.esc()}</dd>" }.orEmpty()}<dt>Recargo por pagar aquí</dt><dd>US$ 0.00</dd></dl><p class="note">Este comprobante no es una factura.</p>"""

    private fun layout(title: String, body: String) = """<!doctype html><html lang="es"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><title>${title.esc()}</title><style>
body{font:16px/1.5 system-ui,sans-serif;margin:0;background:#f4f5f7;color:#16181d}main{max-width:26rem;margin:8vh auto;padding:2rem;background:#fff;border-radius:1rem}
h1{font-size:2rem;margin:.25rem 0 1.5rem}.merchant{margin:0;font-weight:600}dl{margin:0 0 1.5rem}dt{color:#5a6070;font-size:.875rem}dd{margin:0 0 .75rem;overflow-wrap:anywhere}
button{width:100%;padding:.9rem;border:0;border-radius:.6rem;background:#16181d;color:#fff;font:inherit;font-weight:600;cursor:pointer}.note{color:#5a6070;font-size:.875rem}
.state{font-weight:600}.warning{padding:.75rem;border-radius:.6rem;background:#fff3d6}</style></head><body><main>$body</main></body></html>"""

    private fun html(status: HttpStatus, body: String) = ResponseEntity.status(status).contentType(MediaType("text", "html", Charsets.UTF_8))
        .header("Cache-Control", "no-store").header("Referrer-Policy", "no-referrer").header("X-Robots-Tag", "noindex")
        // form-action permite https: porque la respuesta al formulario redirige a Nuvei.
        .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; form-action 'self' https:; frame-ancestors 'none'; base-uri 'none'").body(body)

    private fun String.esc() = HtmlUtils.htmlEscape(this, "UTF-8")
    private companion object { val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy"); val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm") }
}
