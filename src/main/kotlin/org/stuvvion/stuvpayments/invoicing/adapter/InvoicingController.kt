package org.stuvvion.stuvpayments.invoicing.adapter

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.invoicing.application.CreditNoteService
import org.stuvvion.stuvpayments.invoicing.application.EmissionPoint
import org.stuvvion.stuvpayments.invoicing.application.InvoicingService
import org.stuvvion.stuvpayments.invoicing.domain.CreditNote
import org.stuvvion.stuvpayments.invoicing.domain.CreditNoteStatus
import org.stuvvion.stuvpayments.invoicing.domain.Invoice
import org.stuvvion.stuvpayments.invoicing.domain.InvoiceStatus
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

/** [available] false: el servidor no está conectado con Facturación. */
data class InvoicingSettingsResponse(val available: Boolean, val enabled: Boolean, val emissionPointId: UUID?, val emissionPoint: String?)
class InvoicingSettingsRequest(val enabled: Boolean, val emissionPointId: UUID)

/**
 * [totalCents] puede ser un centavo menos que [amountCents]: ver TaxBreakdown. [needsCreditNote]: el pago se devolvió y la nota no saldrá sola.
 * [creditNote]: su número, o lo que alguien anotó. [creditNoteStatus] null: no hace falta o todavía no entra en la cola.
 */
data class InvoiceResponse(
    val obligationId: UUID, val reference: String, val payerName: String, val amountCents: Long, val status: InvoiceStatus, val totalCents: Long?, val accessKey: String?, val authorizationNumber: String?,
    val authorizedAt: Instant?, val lastError: String?, val hasPdf: Boolean, val refunded: Boolean, val needsCreditNote: Boolean, val creditNote: String?, val creditNoteStatus: CreditNoteStatus?,
    val creditNoteError: String?, val hasCreditNotePdf: Boolean, val createdAt: Instant,
)
class CreditNoteRequest(val number: String)

@RestController
@RequestMapping("/api/v1")
class InvoicingController(private val invoicing: InvoicingService, private val creditNotes: CreditNoteService) {
    @GetMapping("/invoicing-settings")
    suspend fun settings(auth: Authentication): InvoicingSettingsResponse =
        invoicing.settings(auth.owner()).let { InvoicingSettingsResponse(invoicing.available, it?.enabled == true, it?.emissionPointId, it?.emissionPoint) }

    @GetMapping("/invoicing-settings/emission-points")
    suspend fun points(auth: Authentication): List<EmissionPoint> = invoicing.emissionPoints(auth.owner())

    @PutMapping("/invoicing-settings")
    suspend fun save(auth: Authentication, @RequestBody b: InvoicingSettingsRequest): InvoicingSettingsResponse =
        invoicing.save(auth.owner(), b.enabled, b.emissionPointId, auth.name).let { InvoicingSettingsResponse(true, it.enabled, it.emissionPointId, it.emissionPoint) }

    /** Las que necesitan que alguien complete datos, corrija un rechazo o resuelva una nota de crédito que no se pudo emitir. */
    @GetMapping("/invoices/attention")
    suspend fun attention(auth: Authentication, @RequestParam(defaultValue = "50") limit: Int): List<InvoiceResponse> = views(invoicing.attention(auth.organizationId(), limit))

    /** 404 si el cobro no tiene factura: no está pagado, o se pagó con la facturación apagada. */
    @GetMapping("/obligations/{id}/invoice")
    suspend fun invoice(auth: Authentication, @PathVariable id: UUID): InvoiceResponse = invoicing.invoice(auth.organizationId(), id)?.let { views(listOf(it)).single() } ?: throw NotFoundException("invoice")

    @GetMapping("/obligations/{id}/invoice.pdf")
    suspend fun pdf(auth: Authentication, @PathVariable id: UUID): ResponseEntity<ByteArray> = pdf("factura-$id", invoicing.pdf(auth.organizationId(), id))

    @GetMapping("/obligations/{id}/credit-note.pdf")
    suspend fun creditNotePdf(auth: Authentication, @PathVariable id: UUID): ResponseEntity<ByteArray> = pdf("nota-de-credito-$id", creditNotes.pdf(auth.organizationId(), id))

    /** A nombre de quién va la factura. También reintenta una rechazada o detenida. */
    @PutMapping("/obligations/{id}/buyer")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun setBuyer(auth: Authentication, @PathVariable id: UUID, @RequestBody b: Buyer) = invoicing.setBuyer(auth.organizationId(), id, b)

    /** Anota cómo se resolvió una que no se pudo emitir. */
    @PostMapping("/obligations/{id}/invoice/credit-note")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun creditNote(auth: Authentication, @PathVariable id: UUID, @RequestBody b: CreditNoteRequest) = creditNotes.record(auth.owner(), id, b.number)

    /** Vuelve a emitir una rechazada. */
    @PostMapping("/obligations/{id}/invoice/credit-note/retry")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun retryCreditNote(auth: Authentication, @PathVariable id: UUID) = creditNotes.retry(auth.owner(), id)

    private fun pdf(name: String, content: ByteArray) = ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$name.pdf\"").header(HttpHeaders.CACHE_CONTROL, "no-store").body(content)

    private suspend fun views(invoices: List<Invoice>) = creditNotes.of(invoices).let { notes -> invoices.map { it.view(notes[it.paymentId]) } }

    private fun Invoice.view(note: CreditNote?) = InvoiceResponse(
        obligationId, reference, payerName, amountCents, status, totalCents, accessKey, authorizationNumber, authorizedAt, lastError, status == InvoiceStatus.AUTHORIZED, refundedAt != null,
        creditNote == null && note?.stopped == true, creditNote, note?.status, note?.lastError, note?.status == CreditNoteStatus.AUTHORIZED, createdAt,
    )
}

class InvoiceScheduler(private val invoicing: InvoicingService, private val creditNotes: CreditNoteService) {
    @Scheduled(initialDelayString = "PT20S", fixedDelayString = "PT20S")
    fun run() = runBlocking { invoicing.processDue(); creditNotes.processDue() }
}
