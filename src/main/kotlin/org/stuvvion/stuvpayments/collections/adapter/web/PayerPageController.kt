package org.stuvvion.stuvpayments.collections.adapter.web

import java.net.URI
import java.time.format.DateTimeFormatter
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.collections.application.PayerView
import org.stuvvion.stuvpayments.collections.application.PayerDevice
import org.stuvvion.stuvpayments.collections.application.PaymentLinkService
import org.stuvvion.stuvpayments.collections.domain.ObligationStatus
import org.stuvvion.stuvpayments.collections.domain.Payment
import org.stuvvion.stuvpayments.shared.adapter.PublicPage
import org.stuvvion.stuvpayments.shared.adapter.PublicPage.esc
import org.stuvvion.stuvpayments.shared.application.Brands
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
class PayerPageController(private val links: PaymentLinkService, private val brands: Brands) {

    @GetMapping("/p/{token}")
    suspend fun page(@PathVariable token: String): ResponseEntity<String> = try {
        PublicPage.html(HttpStatus.OK, render(token, links.view(token), null))
    } catch (_: NotFoundException) {
        PublicPage.missing()
    }

    @PostMapping("/p/{token}")
    suspend fun pay(@PathVariable token: String, request: ServerHttpRequest): ResponseEntity<String> = try {
        // Detrás de Nginx: la dirección real del pagador llega en X-Forwarded-For.
        val ip = request.headers.getFirst("X-Forwarded-For")?.substringBefore(',')?.trim()?.take(45) ?: request.remoteAddress?.address?.hostAddress
        val payer = PayerDevice(ip ?: "127.0.0.1", request.headers.getFirst("User-Agent")?.take(255) ?: "unknown")
        ResponseEntity.status(HttpStatus.SEE_OTHER).location(URI.create(links.checkout(token, payer))).header("Referrer-Policy", "no-referrer").header("Cache-Control", "no-store").build()
    } catch (_: NotFoundException) {
        PublicPage.missing()
    } catch (_: ConflictException) {
        PublicPage.html(HttpStatus.CONFLICT, render(token, links.view(token), "Ahora no se puede iniciar el pago. Si acabas de pagar, espera unos minutos y vuelve a abrir esta página."))
    } catch (_: ProviderException) {
        PublicPage.html(HttpStatus.BAD_GATEWAY, render(token, links.view(token), "La pasarela de pago no responde. No se ha cobrado nada; inténtalo de nuevo en unos minutos."))
    }

    private suspend fun render(token: String, v: PayerView, warning: String?): String {
        val o = v.obligation
        val state = when (o.status) {
            ObligationStatus.PENDING -> """<form method="post"><button>Pagar con tarjeta</button></form>
                <p class="note">Pagas en la página segura de la pasarela de pago. Si ya pagaste, la confirmación puede tardar unos minutos: no pagues de nuevo.</p>"""
            ObligationStatus.PAID -> """<p class="state">Pago recibido. Gracias.</p>${v.payment?.let(::proof).orEmpty()}"""
            ObligationStatus.CANCELLED -> """<p class="state">Este cobro fue anulado. No tienes que pagarlo.</p>"""
            ObligationStatus.REFUNDED -> """<p class="state">Este pago fue devuelto.</p>"""
        }
        val due = o.dueDate?.let { "<dt>Vence</dt><dd>${it.format(DATE)}</dd>" }.orEmpty()
        return PublicPage.layout("Pago a ${v.merchant}", """<p class="merchant">${v.merchant.esc()}</p><h1>US$ ${Money.decimal(o.amountCents).toPlainString()}</h1>
            <dl><dt>Concepto</dt><dd>${o.concept.esc()}</dd><dt>Referencia</dt><dd>${o.reference.esc()}</dd>$due</dl>
            ${warning?.let { """<p class="warning" role="alert">${it.esc()}</p>""" }.orEmpty()}$state${o.returnUrl?.let { """<p><a href="${it.esc()}" rel="noreferrer">Volver a ${v.merchant.esc()}</a></p>""" }.orEmpty()}<p class="note"><a href="/p/${token.esc()}/reclamo">¿Algún problema? Presenta un reclamo</a></p>${PublicPage.privacy(v.privacyUrl)}""", brands.of(v.obligation.organizationId))
    }

    /** Datos para que quien pagó guarde o imprima su comprobante desde el navegador. */
    private fun proof(p: Payment) = """<dl><dt>Fecha</dt><dd>${EcuadorTime.local(p.approvedAt).format(DATE_TIME)}</dd><dt>Transacción</dt><dd>${p.providerTx.esc()}</dd>
        ${p.authorizationCode?.let { "<dt>Autorización o recibo</dt><dd>${it.esc()}</dd>" }.orEmpty()}<dt>Recargo por pagar aquí</dt><dd>US$ 0.00</dd></dl><p class="note">Este comprobante no es una factura.</p>"""

    private companion object { val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy"); val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm") }
}
