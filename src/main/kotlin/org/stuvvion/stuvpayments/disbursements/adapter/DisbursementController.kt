package org.stuvvion.stuvpayments.disbursements.adapter

import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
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
import org.stuvvion.stuvpayments.disbursements.application.AccountType
import org.stuvvion.stuvpayments.disbursements.application.Batch
import org.stuvvion.stuvpayments.disbursements.application.BatchStatus
import org.stuvvion.stuvpayments.disbursements.application.DisbursementService
import org.stuvvion.stuvpayments.disbursements.application.ItemStatus
import org.stuvvion.stuvpayments.shared.adapter.Csv
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.shared.adapter.owner

class PaidRequest(val reference: String)
class DisbursementSettings(val selfApproval: Boolean)
class RejectRequest(val reason: String)

data class BatchResponse(
    val id: UUID, val name: String, val status: BatchStatus, val count: Int, val totalCents: Long, val createdAt: Instant, val approvedAt: Instant?, val exportedAt: Instant?,
)
/** [account] y [document] salen ocultos salvo los últimos cuatro caracteres; completos solo en el archivo para el banco. */
data class ItemResponse(
    val line: Int, val name: String, val document: String, val bank: String, val accountType: AccountType, val account: String, val amountCents: Long, val concept: String,
    val status: ItemStatus, val detail: String?,
)
data class BatchDetailResponse(val batch: BatchResponse, val items: List<ItemResponse>)

/** Cualquier miembro prepara órdenes; verlas completas, aprobar, descargar y cerrar es del propietario. */
@RestController
@RequestMapping("/api/v1/disbursements")
class DisbursementController(private val disbursements: DisbursementService) {
    @PostMapping(consumes = ["text/csv"])
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun create(auth: Authentication, @RequestParam name: String, @RequestBody csv: String) = disbursements.create(auth.organizationId(), name, csv, auth.name).view()

    @GetMapping
    suspend fun list(auth: Authentication) = disbursements.list(auth.owner()).map { it.view() }

    @GetMapping("/settings")
    suspend fun settings(auth: Authentication) = DisbursementSettings(disbursements.selfApproval(auth.owner()))

    @PutMapping("/settings")
    suspend fun saveSettings(auth: Authentication, @RequestBody b: DisbursementSettings): DisbursementSettings {
        disbursements.allowSelfApproval(auth.owner(), b.selfApproval, auth.name)
        return b
    }

    @GetMapping("/{id}")
    suspend fun detail(auth: Authentication, @PathVariable id: UUID): BatchDetailResponse = disbursements.detail(auth.owner(), id).let { (batch, items) ->
        BatchDetailResponse(batch.view(), items.map { ItemResponse(it.line, it.name, masked(it.document), it.bank, it.accountType, masked(it.account), it.amountCents, it.concept, it.status, it.detail) })
    }

    @PostMapping("/{id}/approve")
    suspend fun approve(auth: Authentication, @PathVariable id: UUID) = disbursements.approve(auth.owner(), id, auth.name).view()

    @PostMapping("/{id}/cancel")
    suspend fun cancel(auth: Authentication, @PathVariable id: UUID) = disbursements.cancel(auth.owner(), id, auth.name).view()

    /** Es POST para que la descarga, que lleva cuentas completas, quede en la bitácora. */
    @PostMapping("/{id}/export")
    suspend fun export(auth: Authentication, @PathVariable id: UUID, @RequestParam(defaultValue = "false") again: Boolean): ResponseEntity<Flow<String>> = Csv.file(
        "orden-de-pago.csv", listOf("linea", "nombre", "documento", "banco", "tipo", "cuenta", "valor", "concepto"),
        disbursements.export(auth.owner(), id, again).map { listOf(it.line, it.name, it.document, it.bank, it.accountType.name, it.account, Csv.money(it.amountCents), it.concept) }.asFlow(),
    )

    @PostMapping("/{id}/paid")
    suspend fun paid(auth: Authentication, @PathVariable id: UUID, @RequestBody b: PaidRequest) = disbursements.paid(auth.owner(), id, b.reference, auth.name).view()

    @PostMapping("/{id}/items/{line}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    suspend fun reject(auth: Authentication, @PathVariable id: UUID, @PathVariable line: Int, @RequestBody b: RejectRequest) = disbursements.reject(auth.owner(), id, line, b.reason)

    private fun masked(v: String) = "••••" + v.takeLast(4)
    private fun Batch.view() = BatchResponse(id, name, status, count, totalCents, createdAt, approvedAt, exportedAt)
}
