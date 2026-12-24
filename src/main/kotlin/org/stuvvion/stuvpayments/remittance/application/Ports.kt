package org.stuvvion.stuvpayments.remittance.application

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import org.stuvvion.stuvpayments.remittance.domain.Beneficiary
import org.stuvvion.stuvpayments.remittance.domain.Direction
import org.stuvvion.stuvpayments.remittance.domain.Quote
import org.stuvvion.stuvpayments.remittance.domain.Transfer
import org.stuvvion.stuvpayments.remittance.domain.TransferEvent
import org.stuvvion.stuvpayments.remittance.domain.TransferStatus

class ProviderQuote(val feeCents: Long, val rate: BigDecimal, val receiveAmount: BigDecimal, val expiresAt: Instant)

/**
 * Operador autorizado que recibe y mueve el dinero. Para conectar uno real se implementa esta interfaz: antes hace falta su contrato
 * y confirmar qué autorización necesita STUVVION.
 */
interface RemittanceProvider {
    val name: String
    /** true: no se mueve dinero. */
    val simulated: Boolean
    suspend fun quote(direction: Direction, amountCents: Long, country: String, currency: String): ProviderQuote
    /** [transferId] sirve de clave de idempotencia. Devuelve la referencia del operador. */
    suspend fun send(transferId: UUID, quote: Quote, beneficiary: Beneficiary): String
    /** [last]: el estado que ya se conoce. */
    suspend fun status(reference: String, beneficiary: Beneficiary, last: TransferStatus): TransferStatus
    /** false: ya no se puede cancelar. */
    suspend fun cancel(reference: String): Boolean
}

interface RemittanceRepository {
    suspend fun insertBeneficiary(beneficiary: Beneficiary)
    suspend fun beneficiaries(organizationId: UUID): List<Beneficiary>
    suspend fun beneficiary(organizationId: UUID, id: UUID): Beneficiary?
    suspend fun insertQuote(quote: Quote)
    /** true si tiene una remesa que todavía no termina. */
    suspend fun hasOpenTransfer(beneficiaryId: UUID): Boolean
    suspend fun eraseBeneficiary(organizationId: UUID, id: UUID)
    suspend fun quote(organizationId: UUID, id: UUID): Quote?
    /** false si esa cotización ya se usó. */
    suspend fun insertTransfer(transfer: Transfer): Boolean
    suspend fun transfers(organizationId: UUID, limit: Int): List<Transfer>
    suspend fun transfer(organizationId: UUID, id: UUID): Transfer?
    suspend fun transferOfQuote(organizationId: UUID, quoteId: UUID): Transfer?
    /** Cambia el estado solo si sigue siendo [from] y anota el evento. false si otro lo cambió antes. */
    suspend fun move(id: UUID, from: TransferStatus, to: TransferStatus, providerReference: String?, at: Instant): Boolean
    suspend fun events(transferId: UUID): List<TransferEvent>
}
