package org.stuvvion.stuvpayments.claims.adapter

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.util.MultiValueMap
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.awaitFormData
import org.stuvvion.stuvpayments.claims.application.ClaimService
import org.stuvvion.stuvpayments.claims.domain.Claim
import org.stuvvion.stuvpayments.claims.domain.ClaimContent
import org.stuvvion.stuvpayments.claims.domain.ClaimKind
import org.stuvvion.stuvpayments.collections.api.PublicCharge
import org.stuvvion.stuvpayments.shared.adapter.PublicPage
import org.stuvvion.stuvpayments.shared.adapter.PublicPage.esc
import org.stuvvion.stuvpayments.shared.application.Brands
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.EcuadorTime
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

/** Reclamos de quien paga, sin cuenta: basta el enlace de su cobro. Quien lo tenga ve las respuestas, pero no el nombre ni el contacto de quien reclamó. */
@RestController
class ClaimPageController(private val claims: ClaimService, private val brands: Brands) {
    @GetMapping("/p/{token}/reclamo")
    suspend fun page(@PathVariable token: String): ResponseEntity<String> = try {
        val charge = claims.publicCharge(token)
        PublicPage.html(HttpStatus.OK, render(token, charge, claims.ofCharge(charge), null, null, null))
    } catch (_: NotFoundException) { PublicPage.missing() }

    @PostMapping("/p/{token}/reclamo")
    suspend fun submit(@PathVariable token: String, exchange: ServerWebExchange): ResponseEntity<String> {
        val charge = try { claims.publicCharge(token) } catch (_: NotFoundException) { return PublicPage.missing() }
        val form = exchange.awaitFormData()
        fun field(name: String) = form.getFirst(name).orEmpty()
        return try {
            val content = ClaimContent(
                ClaimKind.entries.find { it.name == field("kind") } ?: throw InvalidInputException("kind"), field("claimant"), field("contact"), field("description"),
                runCatching { LocalDate.parse(field("happenedOn")) }.getOrElse { throw InvalidInputException("happenedOn") }, field("request"),
            )
            val done = claims.submit(charge, content)
            PublicPage.html(HttpStatus.CREATED, render(token, charge, claims.ofCharge(charge), done, null, null))
        } catch (e: InvalidInputException) {
            PublicPage.html(HttpStatus.BAD_REQUEST, render(token, charge, claims.ofCharge(charge), null, problem(e.message.orEmpty()), form))
        } catch (_: ConflictException) {
            PublicPage.html(HttpStatus.CONFLICT, render(token, charge, claims.ofCharge(charge), null, "Ya hay varios reclamos sin responder para este cobro. Espera la respuesta antes de presentar otro.", form))
        }
    }

    private fun problem(message: String) = when (message.substringBefore(' ')) {
        "claimant" -> "Escribe tu nombre (de 3 a 100 letras)."
        "contact" -> "Escribe un correo o un teléfono para responderte."
        "description" -> "Cuéntanos qué pasó con un poco más de detalle (de 10 a 2000 letras)."
        "request" -> "Escribe qué solución pides (de 3 a 500 letras)."
        "happenedOn" -> "Revisa la fecha del problema: no puede ser futura."
        else -> "Elige un motivo."
    }

    private suspend fun render(token: String, charge: PublicCharge, all: List<Claim>, done: Claim?, error: String?, form: MultiValueMap<String, String>?): String {
        fun old(name: String) = form?.getFirst(name).orEmpty().esc()
        val today = claims.today()
        val receipt = done?.let { """<p class="state" role="status">Recibimos tu reclamo. Tu número es ${it.label}.</p><p>Te responderemos hasta el ${it.dueOn.format(DATE)}. Guarda esta página: aquí verás la respuesta.</p>""" }.orEmpty()
        val list = all.joinToString("") { c ->
            """<dt>${c.label} · ${c.content.kind.label()}</dt><dd>""" + (if (c.answeredAt == null) "Recibido el ${EcuadorTime.local(c.createdAt).format(DATE)}. Responderemos hasta el ${c.dueOn.format(DATE)}."
            else "Respondido el ${EcuadorTime.local(c.answeredAt).format(DATE)}: ${c.answer.orEmpty().esc().replace("\n", "<br>")}") + "</dd>"
        }.let { if (it.isEmpty()) "" else "<h2>Reclamos de este cobro</h2><dl>$it</dl>" }
        val options = ClaimKind.entries.joinToString("") { """<option value="${it.name}"${if (old("kind") == it.name) " selected" else ""}>${it.label()}</option>""" }
        val fields = if (done != null) "" else """${error?.let { """<p class="warning" role="alert">${it.esc()}</p>""" }.orEmpty()}<form method="post">
            <label>Motivo<select name="kind" required><option value="">Elige uno</option>$options</select></label>
            <label>¿Cuándo ocurrió?<input type="date" name="happenedOn" max="$today" value="${old("happenedOn")}" required></label>
            <label>¿Qué pasó?<textarea name="description" rows="4" minlength="10" maxlength="2000" required>${old("description")}</textarea></label>
            <label>¿Qué solución pides?<textarea name="request" rows="2" minlength="3" maxlength="500" required>${old("request")}</textarea></label>
            <label>Tu nombre<input name="claimant" minlength="3" maxlength="100" autocomplete="name" value="${old("claimant")}" required></label>
            <label>Correo o teléfono para responderte<input name="contact" minlength="7" maxlength="250" value="${old("contact")}" required></label>
            <p class="note">No escribas números de tarjeta ni contraseñas. ${charge.merchant.esc()} usará estos datos solo para atender tu reclamo.</p><button>Enviar reclamo</button></form>"""
        return PublicPage.layout("Reclamo a ${charge.merchant}", """<p class="merchant">${charge.merchant.esc()}</p><h1>Reclamos</h1><p>${charge.concept.esc()} · ${charge.reference.esc()}</p>$receipt$fields$list<p><a href="/p/${token.esc()}">Volver al cobro</a></p>${PublicPage.privacy(charge.privacyUrl)}""", brands.of(charge.organizationId))
    }

    private companion object { val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy") }
}
