package org.stuvvion.stuvpayments.settlements.adapter

import java.time.LocalDate
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.collections.api.SettlementResult
import org.stuvvion.stuvpayments.settlements.application.SettlementService
import org.stuvvion.stuvpayments.shared.adapter.owner

data class SettlementRowResponse(val line: Int, val transaction: String, val grossCents: Long, val netCents: Long, val paidOn: LocalDate, val result: SettlementResult)

/** [differences]: solo las líneas que no cuadraron. */
data class SettlementResponse(val id: UUID, val totals: Map<SettlementResult, Int>, val differences: List<SettlementRowResponse>)

@RestController
class SettlementController(private val settlements: SettlementService) {
    @PostMapping("/api/v1/settlements", consumes = ["text/csv"])
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun import(auth: Authentication, @RequestBody csv: String): SettlementResponse {
        val report = settlements.import(auth.owner(), auth.name, csv)
        return SettlementResponse(
            report.id, report.rows.groupingBy { it.result }.eachCount(),
            report.rows.filter { it.result != SettlementResult.MATCHED }.map { SettlementRowResponse(it.row.number, it.row.providerTx, it.row.grossCents, it.row.netCents, it.row.paidOn, it.result) },
        )
    }
}
