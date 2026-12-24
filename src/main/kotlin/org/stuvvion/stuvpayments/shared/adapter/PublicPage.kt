package org.stuvvion.stuvpayments.shared.adapter

import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.util.HtmlUtils
import org.stuvvion.stuvpayments.shared.application.Brand

/** Páginas que ve quien paga: sin sesión, sin scripts y sin guardar copia. */
object PublicPage {
    fun String.esc(): String = HtmlUtils.htmlEscape(this, "UTF-8")

    /** Enlace al aviso de privacidad de quien cobra, si lo indicó. */
    fun privacy(url: String) = if (url.isEmpty()) "" else """<p class="note"><a href="${url.esc()}" rel="noopener noreferrer">Aviso de privacidad</a></p>"""

    fun missing() = html(HttpStatus.NOT_FOUND, layout("Cobro no encontrado", "<h1>Cobro no encontrado</h1><p>Revisa que el enlace esté completo.</p>"))

    /** [body] es HTML ya escapado. */
    fun layout(title: String, body: String, brand: Brand? = null) = """<!doctype html><html lang="es"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><title>${title.esc()}</title><style>
body{font:16px/1.5 system-ui,sans-serif;margin:0;background:#f4f5f7;color:#16181d}main{max-width:26rem;margin:8vh auto;padding:2rem;background:#fff;border-radius:1rem}
h1{font-size:2rem;margin:.25rem 0 1.5rem}h2{font-size:1.1rem;margin:2rem 0 1rem}.merchant{margin:0;font-weight:600}dl{margin:0 0 1.5rem}dt{color:#5a6070;font-size:.875rem}dd{margin:0 0 .75rem;overflow-wrap:anywhere}
label{display:block;margin:0 0 1rem;font-size:.875rem;font-weight:600}input,select,textarea{display:block;box-sizing:border-box;width:100%;margin-top:.25rem;padding:.7rem;border:1px solid #8a90a0;border-radius:.6rem;background:#fff;color:inherit;font:inherit;font-size:1rem}a{color:inherit}
button{width:100%;padding:.9rem;border:0;border-radius:.6rem;background:#16181d;color:#fff;font:inherit;font-weight:600;cursor:pointer}.note{color:#5a6070;font-size:.875rem}
.state{font-weight:600}.warning{padding:.75rem;border-radius:.6rem;background:#fff3d6}.logo{display:block;max-width:12rem;max-height:3.5rem;margin:0 0 1rem}${brand?.let { "main{border-top:.4rem solid ${it.color.esc()}}button{background:${it.color.esc()}}" }.orEmpty()}</style></head><body><main>${brand?.logoPath?.let { """<img class="logo" src="${it.esc()}" alt="${brand.name.esc()}">""" }.orEmpty()}$body${brand?.let { """<p class="note">Un servicio de ${it.name.esc()}${if (it.support.isEmpty()) "" else " · ${it.support.esc()}"}</p>""" }.orEmpty()}</main></body></html>"""

    fun html(status: HttpStatus, body: String): ResponseEntity<String> = ResponseEntity.status(status).contentType(MediaType("text", "html", Charsets.UTF_8))
        .header("Cache-Control", "no-store").header("Referrer-Policy", "no-referrer").header("X-Robots-Tag", "noindex")
        // form-action permite https: porque la respuesta al formulario de pago redirige a Nuvei.
        .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'; form-action 'self' https:; frame-ancestors 'none'; base-uri 'none'").body(body)
}
