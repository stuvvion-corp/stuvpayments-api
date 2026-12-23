package org.stuvvion.stuvpayments.signatures.application

import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.ObligationsApi
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.NotFoundException
import org.stuvvion.stuvpayments.signatures.domain.Signature

interface SignatureRepository {
    suspend fun insert(s: Signature)
    /** Vacía las firmas del cobro. Queda su huella. */
    suspend fun erase(obligationId: UUID)
    suspend fun list(organizationId: UUID, obligationId: UUID): List<Signature>
    /** Cobros firmados con ese documento. */
    suspend fun signedBy(organizationId: UUID, document: String): List<UUID>
}

class SignatureService(private val repo: SignatureRepository, private val obligations: ObligationsApi, private val clock: Clock) : PersonalDataHolder {

    suspend fun statement(organizationId: UUID, obligationId: UUID): String = obligations.statement(organizationId, obligationId) ?: throw NotFoundException("obligation")

    /** [shown] es el texto que la persona tuvo delante: si ya no es el vigente, no se guarda la firma. */
    suspend fun capture(organizationId: UUID, obligationId: UUID, name: String, document: String, shown: String, image: ByteArray, by: String): Signature {
        val signer = name.trim()
        val doc = document.trim()
        if (signer.length !in 3..100 || signer.any { it.isISOControl() }) throw InvalidInputException("signerName must have 3-100 characters")
        if (!DOCUMENT.matches(doc)) throw InvalidInputException("signerDocument is not valid")
        if (image.size > MAX_BYTES || image.size < PNG.size || !image.copyOf(PNG.size).contentEquals(PNG)) throw InvalidInputException("image must be a PNG up to ${MAX_BYTES / 1024} KB")
        if (shown != statement(organizationId, obligationId)) throw ConflictException("the text to sign has changed")
        val id = UUID.randomUUID()
        val at = clock.instant().truncatedTo(ChronoUnit.MICROS)
        return Signature(id, organizationId, obligationId, signer, doc, shown, image, Signature.evidence(id, obligationId, signer, doc, shown, image, by, at), by, at).also { repo.insert(it) }
    }

    suspend fun list(organizationId: UUID, obligationId: UUID): List<Signature> { statement(organizationId, obligationId); return repo.list(organizationId, obligationId) }

    override suspend fun holding(organizationId: UUID, identifier: String): List<UUID> = repo.signedBy(organizationId, identifier)
    override suspend fun erase(obligationId: UUID, complete: Boolean) { if (complete) repo.erase(obligationId) }

    private companion object {
        const val MAX_BYTES = 200 * 1024
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val DOCUMENT = Regex("^[A-Za-z0-9-]{5,20}$") // cédula, RUC o pasaporte
    }
}
