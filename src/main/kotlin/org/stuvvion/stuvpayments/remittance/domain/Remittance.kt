package org.stuvvion.stuvpayments.remittance.domain

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

enum class Direction { SEND, RECEIVE }
enum class PayoutMethod { CASH_PICKUP, BANK_ACCOUNT }

enum class TransferStatus {
    CREATED, SENT, IN_TRANSIT, PAID_OUT, REJECTED, CANCELLED;

    val final get() = this == PAID_OUT || this == REJECTED || this == CANCELLED
    /** El estado solo avanza: un aviso atrasado del operador no puede retroceder una remesa. */
    fun canBecome(next: TransferStatus) = !final && next != this && (next.final || next.ordinal > ordinal)
}

/** [document] y [account] en claro solo dentro de la aplicación; en la base van cifrados. */
data class Beneficiary(
    val id: UUID, val organizationId: UUID, val name: String, val country: String, val method: PayoutMethod, val document: String, val account: String?, val createdAt: Instant,
)

/** [amountCents] y [feeCents] en USD. [receiveAmount] en [currency]. */
data class Quote(
    val id: UUID, val organizationId: UUID, val beneficiaryId: UUID, val direction: Direction, val amountCents: Long, val feeCents: Long, val currency: String,
    val rate: BigDecimal, val receiveAmount: BigDecimal, val provider: String, val expiresAt: Instant, val createdAt: Instant,
)

data class Transfer(
    val id: UUID, val organizationId: UUID, val quoteId: UUID, val status: TransferStatus, val providerReference: String?, val createdBy: String, val createdAt: Instant, val updatedAt: Instant,
)

data class TransferEvent(val status: TransferStatus, val at: Instant)
