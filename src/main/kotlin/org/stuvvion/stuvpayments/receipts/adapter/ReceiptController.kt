package org.stuvvion.stuvpayments.receipts.adapter

import java.time.Instant
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.receipts.application.ReceiptService
import org.stuvvion.stuvpayments.shared.adapter.organizationId

/** [refund]: confirma una devolución. [at]: cuándo se pagó o se devolvió. */
data class FailedReceiptResponse(val id: UUID, val obligationId: UUID, val refund: Boolean, val reference: String, val payerName: String, val payerEmail: String, val amountCents: Long, val at: Instant)

@RestController
@RequestMapping("/api/v1/receipts")
class ReceiptController(private val receipts: ReceiptService) {
    /** Correos de confirmación que se abandonaron tras varios intentos, del más antiguo al más reciente. */
    @GetMapping("/failed")
    suspend fun failed(auth: Authentication): List<FailedReceiptResponse> =
        receipts.failed(auth.organizationId()).map { (r, o) -> FailedReceiptResponse(r.id, r.obligationId, r.refund, o.reference, o.payerName, o.payerEmail, r.amountCents, r.at) }

    @PostMapping("/{id}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    suspend fun retry(auth: Authentication, @PathVariable id: UUID) = receipts.retry(auth.organizationId(), id)
}
