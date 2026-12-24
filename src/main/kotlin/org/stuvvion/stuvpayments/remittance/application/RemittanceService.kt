package org.stuvvion.stuvpayments.remittance.application

import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.OwnRecords
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.remittance.domain.Beneficiary
import org.stuvvion.stuvpayments.remittance.domain.Direction
import org.stuvvion.stuvpayments.remittance.domain.PayoutMethod
import org.stuvvion.stuvpayments.remittance.domain.Quote
import org.stuvvion.stuvpayments.remittance.domain.Transfer
import org.stuvvion.stuvpayments.remittance.domain.TransferEvent
import org.stuvvion.stuvpayments.remittance.domain.TransferStatus
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

class TransferView(val transfer: Transfer, val quote: Quote, val beneficiary: Beneficiary, val events: List<TransferEvent>)

/** Cotiza, envía y sigue remesas a través de un [RemittanceProvider]. No toca la contabilidad: el dinero nunca pasa por STUVVION. */
class RemittanceService(private val repo: RemittanceRepository, private val provider: RemittanceProvider?, private val tx: TransactionRunner, private val clock: Clock) : PersonalDataHolder {
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    val providerName: String? get() = provider?.name
    val simulated: Boolean get() = provider?.simulated == true

    private fun active() = provider ?: throw ConflictException("remittances are not available")

    suspend fun addBeneficiary(organizationId: UUID, name: String, country: String, method: PayoutMethod, document: String, account: String?): Beneficiary {
        active()
        val cleanCountry = country.trim().uppercase()
        if (!COUNTRY.matches(cleanCountry)) throw InvalidInputException("country must be a two letter code")
        val cleanAccount = account?.trim()?.ifEmpty { null }
        if (method == PayoutMethod.BANK_ACCOUNT && cleanAccount == null) throw InvalidInputException("account is required for a bank deposit")
        val b = Beneficiary(UUID.randomUUID(), organizationId, text(name, "name", 100), cleanCountry, method, text(document, "document", 30),
            cleanAccount?.takeIf { method == PayoutMethod.BANK_ACCOUNT }?.let { text(it, "account", 40) }, now())
        repo.insertBeneficiary(b)
        return b
    }

    suspend fun beneficiaries(organizationId: UUID): List<Beneficiary> = repo.beneficiaries(organizationId)

    suspend fun quote(organizationId: UUID, beneficiaryId: UUID, direction: Direction, amountCents: Long, currency: String): Quote {
        val provider = active()
        if (amountCents !in 1..MAX_CENTS) throw InvalidInputException("amountCents must be between 1 and $MAX_CENTS")
        val cleanCurrency = currency.trim().uppercase()
        if (!CURRENCY.matches(cleanCurrency)) throw InvalidInputException("currency must be a three letter code")
        val beneficiary = repo.beneficiary(organizationId, beneficiaryId) ?: throw NotFoundException("beneficiary")
        val q = provider.quote(direction, amountCents, beneficiary.country, cleanCurrency)
        val quote = Quote(UUID.randomUUID(), organizationId, beneficiary.id, direction, amountCents, q.feeCents, cleanCurrency, q.rate, q.receiveAmount, provider.name, q.expiresAt, now())
        repo.insertQuote(quote)
        return quote
    }

    /** Repetirlo con la misma cotización devuelve la misma remesa. Si el operador no respondió, "Actualizar" lo vuelve a intentar. */
    suspend fun send(organizationId: UUID, quoteId: UUID, by: String): TransferView {
        active()
        repo.transferOfQuote(organizationId, quoteId)?.let { return view(it) }
        val quote = repo.quote(organizationId, quoteId) ?: throw NotFoundException("quote")
        val now = now()
        if (now.isAfter(quote.expiresAt)) throw ConflictException("quote expired")
        val transfer = Transfer(UUID.randomUUID(), organizationId, quote.id, TransferStatus.CREATED, null, by, now, now)
        val inserted = tx.inTransaction { repo.insertTransfer(transfer) }
        if (!inserted) return view(repo.transferOfQuote(organizationId, quoteId) ?: throw ConflictException("quote already used"))
        return refresh(organizationId, transfer.id)
    }

    suspend fun refresh(organizationId: UUID, id: UUID): TransferView {
        val provider = active()
        val t = repo.transfer(organizationId, id) ?: throw NotFoundException("transfer")
        if (!t.status.final) {
            val quote = repo.quote(organizationId, t.quoteId)!!
            val beneficiary = repo.beneficiary(organizationId, quote.beneficiaryId)!!
            val reference = t.providerReference
            if (reference == null) move(t, TransferStatus.SENT, provider.send(t.id, quote, beneficiary))
            else provider.status(reference, beneficiary, t.status).let { if (t.status.canBecome(it)) move(t, it, reference) }
        }
        return detail(organizationId, id)
    }

    suspend fun cancel(organizationId: UUID, id: UUID): TransferView {
        val provider = active()
        val t = repo.transfer(organizationId, id) ?: throw NotFoundException("transfer")
        if (t.status.final) throw ConflictException("the transfer is already closed")
        // Sin referencia no se sabe si el operador la recibió: primero hay que actualizar.
        val reference = t.providerReference ?: throw ConflictException("refresh the transfer before cancelling it")
        if (!provider.cancel(reference)) throw ConflictException("the provider cannot cancel it any more")
        move(t, TransferStatus.CANCELLED, reference)
        return detail(organizationId, id)
    }

    suspend fun list(organizationId: UUID, limit: Int): List<TransferView> = repo.transfers(organizationId, limit.coerceIn(1, 200)).map { view(it) }

    suspend fun detail(organizationId: UUID, id: UUID): TransferView = view(repo.transfer(organizationId, id) ?: throw NotFoundException("transfer"))

    override suspend fun erase(obligationId: UUID, complete: Boolean) = Unit

    /** Un beneficiario con una remesa en curso se conserva hasta que termine. */
    override suspend fun eraseOwn(organizationId: UUID, identifier: String, execute: Boolean): OwnRecords {
        val (open, closed) = repo.beneficiaries(organizationId).filter { it.document.equals(identifier, ignoreCase = true) }.partition { repo.hasOpenTransfer(it.id) }
        if (execute) closed.forEach { repo.eraseBeneficiary(organizationId, it.id) }
        return OwnRecords(closed.size, open.size)
    }

    private suspend fun move(t: Transfer, to: TransferStatus, reference: String) {
        tx.inTransaction { repo.move(t.id, t.status, to, reference, now()) }
    }

    private suspend fun view(t: Transfer): TransferView {
        val quote = repo.quote(t.organizationId, t.quoteId)!!
        return TransferView(t, quote, repo.beneficiary(t.organizationId, quote.beneficiaryId)!!, repo.events(t.id))
    }

    private fun text(v: String, field: String, max: Int): String = v.trim().also {
        if (it.isEmpty() || it.length > max || it.any { c -> c.isISOControl() }) throw InvalidInputException("$field must have 1-$max characters")
    }

    private companion object {
        val COUNTRY = Regex("^[A-Z]{2}$")
        val CURRENCY = Regex("^[A-Z]{3}$")
        const val MAX_CENTS = 100_000_000L
    }
}
