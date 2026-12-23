package org.stuvvion.stuvpayments.ledger.adapter

import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.ledger.api.AccountBalance
import org.stuvvion.stuvpayments.ledger.application.LedgerService
import org.stuvvion.stuvpayments.shared.adapter.organizationId

@RestController
class LedgerController(private val ledger: LedgerService) {
    /** Totales por cuenta, en centavos. */
    @GetMapping("/api/v1/ledger/balances")
    suspend fun balances(auth: Authentication): List<AccountBalance> = ledger.balances(auth.organizationId())
}
