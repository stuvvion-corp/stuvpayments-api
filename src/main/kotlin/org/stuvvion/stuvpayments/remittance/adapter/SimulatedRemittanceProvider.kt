package org.stuvvion.stuvpayments.remittance.adapter

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Duration
import java.util.UUID
import org.stuvvion.stuvpayments.remittance.application.ProviderQuote
import org.stuvvion.stuvpayments.remittance.application.RemittanceProvider
import org.stuvvion.stuvpayments.remittance.domain.Beneficiary
import org.stuvvion.stuvpayments.remittance.domain.Direction
import org.stuvvion.stuvpayments.remittance.domain.Quote
import org.stuvvion.stuvpayments.remittance.domain.TransferStatus

/**
 * Operador de mentira para probar las pantallas: no mueve dinero y no inventa tarifas ni tasas (comisión 0, cambio 1).
 * Cada actualización avanza un paso; si el nombre de quien recibe contiene "RECHAZO", la rechaza.
 */
class SimulatedRemittanceProvider(private val clock: Clock) : RemittanceProvider {
    override val name = "Simulación"
    override val simulated = true

    override suspend fun quote(direction: Direction, amountCents: Long, country: String, currency: String) =
        ProviderQuote(0, BigDecimal.ONE, BigDecimal.valueOf(amountCents, 2).setScale(2, RoundingMode.DOWN), clock.instant().plus(Duration.ofMinutes(10)))

    override suspend fun send(transferId: UUID, quote: Quote, beneficiary: Beneficiary) = "SIM-$transferId"

    override suspend fun status(reference: String, beneficiary: Beneficiary, last: TransferStatus) = when {
        beneficiary.name.contains("RECHAZO", ignoreCase = true) -> TransferStatus.REJECTED
        last == TransferStatus.SENT -> TransferStatus.IN_TRANSIT
        else -> TransferStatus.PAID_OUT
    }

    override suspend fun cancel(reference: String) = true
}
