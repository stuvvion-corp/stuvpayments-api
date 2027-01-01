package org.stuvvion.stuvpayments.collections.application

import java.math.BigDecimal
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import org.stuvvion.stuvpayments.collections.api.Buyer
import org.stuvvion.stuvpayments.collections.api.BuyerIdType
import org.stuvvion.stuvpayments.collections.api.NewCharge
import org.stuvvion.stuvpayments.collections.api.OpenedCharge
import org.stuvvion.stuvpayments.collections.api.ObligationsApi
import org.stuvvion.stuvpayments.collections.domain.BuyerRules
import org.stuvvion.stuvpayments.collections.domain.CollectionSummary
import org.stuvvion.stuvpayments.collections.domain.Incident
import org.stuvvion.stuvpayments.collections.domain.Obligation
import org.stuvvion.stuvpayments.collections.domain.ObligationStatus
import org.stuvvion.stuvpayments.collections.domain.Payment
import org.stuvvion.stuvpayments.ledger.api.EntryKind
import org.stuvvion.stuvpayments.ledger.api.LedgerAccount
import org.stuvvion.stuvpayments.ledger.api.LedgerApi
import org.stuvvion.stuvpayments.ledger.api.Posting
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.shared.domain.ConflictException
import org.stuvvion.stuvpayments.shared.domain.CsvTable
import org.stuvvion.stuvpayments.shared.domain.InvalidInputException
import org.stuvvion.stuvpayments.shared.domain.Money
import org.stuvvion.stuvpayments.shared.domain.NotFoundException

data class NewObligation(
    val reference: String, val payerName: String, val payerEmail: String, val concept: String, val amountCents: Long, val vatPercent: BigDecimal, val dueDate: LocalDate?,
    val buyer: Buyer? = null, val returnUrl: String? = null,
)

/** [accepted] incluye las líneas que ya se habían cargado antes. */
class ImportResult(val accepted: Int, val failed: List<ImportFailure>)
class ImportFailure(val line: Int, val reason: String)

class ObligationDetail(val obligation: Obligation, val payments: List<Payment>)

class ObligationService(private val repo: CollectionRepository, private val ledger: LedgerApi, private val tx: TransactionRunner, private val clock: Clock) : ObligationsApi {
    private val random = SecureRandom()
    private fun now() = clock.instant().truncatedTo(ChronoUnit.MICROS)

    /** Repetir la misma petición con la misma clave devuelve la obligación ya creada. */
    suspend fun create(organizationId: UUID, idempotencyKey: String, input: NewObligation, enforceBuyer: Boolean = true): Obligation {
        val key = idempotencyKey.trim()
        if (key.length !in 8..100) throw InvalidInputException("Idempotency-Key must have 8-100 characters")
        val clean = validated(input)
        val hash = hash(clean)
        existing(organizationId, key, hash)?.let { return it }
        if (enforceBuyer && clean.buyer == null && repo.requiresBuyer(organizationId)) throw InvalidInputException("buyer is required by this organization")
        val now = now()
        val token = ByteArray(24).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val created = Obligation(
            UUID.randomUUID(), organizationId, clean.reference, token, clean.payerName, clean.payerEmail, clean.concept, clean.amountCents, clean.vatPercent, clean.dueDate,
            ObligationStatus.PENDING, now, now, clean.buyer, clean.returnUrl,
        )
        val inserted = tx.inTransaction {
            repo.insertObligation(created, key, hash).also {
                if (it) ledger.post(organizationId, EntryKind.OBLIGATION_ISSUED, created.id, now,
                    listOf(Posting(LedgerAccount.PAYER_RECEIVABLE, created.amountCents), Posting(LedgerAccount.CLIENT_INCOME, -created.amountCents)))
            }
        }
        // Dos peticiones simultáneas con la misma clave: gana una y la otra devuelve el mismo resultado.
        return if (inserted) created else existing(organizationId, key, hash) ?: throw ConflictException("reference already exists")
    }

    override suspend fun requiresBuyer(organizationId: UUID): Boolean = repo.requiresBuyer(organizationId)
    /** Vale para los cobros que se creen desde ahora. */
    suspend fun saveRequiresBuyer(organizationId: UUID, required: Boolean) = repo.saveRequiresBuyer(organizationId, required)

    override suspend fun privacyUrl(organizationId: UUID): String = repo.privacyUrl(organizationId)
    /** Lo muestran las páginas de pago y de reclamos. Vacío: se quita. */
    suspend fun savePrivacyUrl(organizationId: UUID, url: String): String {
        val clean = url.trim()
        if (clean.isNotEmpty() && !https(clean)) throw InvalidInputException("privacy url must be https://host/path")
        repo.savePrivacyUrl(organizationId, clean)
        return clean
    }

    suspend fun detail(organizationId: UUID, id: UUID): ObligationDetail {
        val o = repo.obligation(organizationId, id) ?: throw NotFoundException("obligation")
        return ObligationDetail(o, repo.payments(o.id))
    }

    suspend fun list(organizationId: UUID, status: ObligationStatus?, before: UUID?, limit: Int): List<Obligation> =
        repo.obligations(organizationId, status, before?.let { repo.obligation(organizationId, it) ?: throw InvalidInputException("unknown cursor") }, limit.coerceIn(1, 200))

    suspend fun byReference(organizationId: UUID, reference: String): Obligation? = repo.obligationByReference(organizationId, reference.trim())

    /** El enlace de Nuvei puede seguir abierto unos minutos: un pago que llegue después queda como pago por devolver. */
    suspend fun cancel(organizationId: UUID, id: UUID): Obligation = tx.inTransaction {
        repo.obligation(organizationId, id) ?: throw NotFoundException("obligation")
        val o = repo.lockObligation(id)!!
        when (o.status) {
            ObligationStatus.CANCELLED -> o
            ObligationStatus.PENDING -> {
                val now = now()
                repo.setStatus(id, ObligationStatus.CANCELLED, now)
                ledger.post(organizationId, EntryKind.OBLIGATION_CANCELLED, id, now,
                    listOf(Posting(LedgerAccount.CLIENT_INCOME, o.amountCents), Posting(LedgerAccount.PAYER_RECEIVABLE, -o.amountCents)))
                o.copy(status = ObligationStatus.CANCELLED, updatedAt = now)
            }
            else -> throw ConflictException("obligation is already paid")
        }
    }

    suspend fun setBuyer(organizationId: UUID, id: UUID, buyer: Buyer) {
        repo.obligation(organizationId, id) ?: throw NotFoundException("obligation")
        repo.setBuyer(id, BuyerRules.validated(buyer), now())
    }

    /**
     * Carga masiva desde otro sistema (colegio, proveedor de internet, gimnasio). Columnas: referencia, nombre, correo, concepto, valor, iva y, si se quiere, vence,
     * identificacion, tipo_id (CEDULA, RUC, PASSPORT o FOREIGN), nombre_factura y direccion.
     * Un error de formato rechaza el archivo; un cobro que no se puede crear se informa por línea. Volver a subir el mismo archivo no duplica nada.
     */
    suspend fun importCsv(organizationId: UUID, csv: String): ImportResult {
        val (separator, rows) = CsvTable.parse(csv, listOf("referencia", "nombre", "correo", "concepto", "valor", "iva"), listOf("vence", "identificacion", "tipo_id", "nombre_factura", "direccion"), MAX_IMPORT)
        val charges = rows.map { row ->
            fun bad(what: String): Nothing = throw InvalidInputException("line ${row.line}: $what")
            val cents = CsvTable.cents(row["valor"], separator) ?: bad("invalid valor")
            val vat = row["iva"].replace(',', '.').toBigDecimalOrNull() ?: bad("invalid iva")
            val due = row["vence"].ifEmpty { null }?.let { runCatching { LocalDate.parse(it) }.getOrNull() ?: bad("vence must be AAAA-MM-DD") }
            val id = row["identificacion"]
            val buyer = if (id.isEmpty()) null else {
                // Sin tipo, 10 dígitos es cédula y 13 es RUC; lo demás hay que indicarlo.
                val type = row["tipo_id"].uppercase().ifEmpty { if (id.all(Char::isDigit) && id.length == 10) "CEDULA" else if (id.all(Char::isDigit) && id.length == 13) "RUC" else "" }
                Buyer(BuyerIdType.entries.find { it.name == type } ?: bad("tipo_id must be CEDULA, RUC, PASSPORT or FOREIGN"), id, row["nombre_factura"].ifEmpty { row["nombre"] }, row["direccion"].ifEmpty { null })
            }
            row.line to NewObligation(row["referencia"], row["nombre"], row["correo"], row["concepto"], cents, vat, due, buyer)
        }
        var accepted = 0
        val failed = mutableListOf<ImportFailure>()
        for ((line, charge) in charges) try {
            create(organizationId, "import-" + sha256(charge.reference.trim()), charge)
            accepted++
        } catch (e: InvalidInputException) {
            failed += ImportFailure(line, e.message.orEmpty())
        } catch (e: ConflictException) {
            failed += ImportFailure(line, "reference already exists with different data")
        }
        return ImportResult(accepted, failed)
    }

    /** Corrige a quién se cobra (derecho de rectificación). Las facturas ya emitidas no cambian; los correos pendientes salen a la dirección nueva. */
    suspend fun correctPayer(organizationId: UUID, id: UUID, name: String, email: String): Obligation = tx.inTransaction {
        repo.obligation(organizationId, id) ?: throw NotFoundException("obligation")
        val o = repo.lockObligation(id)!!
        if (o.payerEmail.isEmpty()) throw ConflictException("personal data of this obligation was erased")
        val cleanName = text(name, "payerName", 100)
        val cleanEmail = email(email)
        val now = now()
        repo.setPayer(id, cleanName, cleanEmail, now)
        o.copy(payerName = cleanName, payerEmail = cleanEmail, updatedAt = now)
    }

    override suspend fun openCharge(organizationId: UUID, key: String, charge: NewCharge): OpenedCharge =
        create(organizationId, key, NewObligation(charge.reference, charge.payerName, charge.payerEmail, charge.concept, charge.amountCents, charge.vatPercent, null, charge.buyer))
            .let { OpenedCharge(it.id, it.publicToken) }

    override suspend fun cancelUnpaid(organizationId: UUID, obligationId: UUID): Boolean = try {
        cancel(organizationId, obligationId).status == ObligationStatus.CANCELLED
    } catch (_: ConflictException) { false }

    suspend fun summary(organizationId: UUID): CollectionSummary = repo.summary(organizationId)

    override suspend fun statement(organizationId: UUID, obligationId: UUID): String? = repo.obligation(organizationId, obligationId)?.let {
        "Acepto el cobro de US$ ${Money.decimal(it.amountCents).toPlainString()} por \"${it.concept}\" (referencia ${it.reference})."
    }

    suspend fun unsettled(organizationId: UUID, limit: Int): List<Payment> = repo.unsettled(organizationId, limit.coerceIn(1, 200))

    suspend fun incidents(organizationId: UUID, resolved: Boolean, limit: Int): List<Incident> = repo.incidents(organizationId, resolved, limit.coerceIn(1, 200))

    suspend fun resolveIncident(organizationId: UUID, id: UUID, by: String, resolution: String) {
        val text = resolution.trim()
        if (text.length !in 5..500) throw InvalidInputException("resolution must have 5-500 characters")
        if (!repo.resolveIncident(organizationId, id, by, text, now())) throw NotFoundException("open incident")
    }

    private suspend fun existing(organizationId: UUID, key: String, hash: String): Obligation? = repo.byIdempotencyKey(organizationId, key)?.let {
        if (it.requestHash != hash) throw ConflictException("Idempotency-Key was already used with different data")
        it.obligation
    }

    private fun validated(i: NewObligation): NewObligation {
        val email = email(i.payerEmail)
        if (i.amountCents !in 1..MAX_CENTS) throw InvalidInputException("amountCents must be between 1 and $MAX_CENTS")
        if (i.vatPercent < BigDecimal.ZERO || i.vatPercent >= BigDecimal(100) || i.vatPercent.stripTrailingZeros().scale() > 2) throw InvalidInputException("vatPercent is not valid")
        return i.copy(
            reference = text(i.reference, "reference", 60), payerName = text(i.payerName, "payerName", 100), payerEmail = email, concept = text(i.concept, "concept", 200),
            vatPercent = i.vatPercent.setScale(2), buyer = i.buyer?.let(BuyerRules::validated),
            returnUrl = i.returnUrl?.trim()?.ifEmpty { null }?.also { if (!https(it)) throw InvalidInputException("returnUrl must be https://host/path") },
        )
    }

    private fun email(v: String): String = v.trim().also {
        if (it.length > 250 || !EMAIL.matches(it)) throw InvalidInputException("payerEmail is not valid")
    }

    private fun https(url: String): Boolean {
        val u = runCatching { URI(url) }.getOrNull()
        return url.length <= 500 && u?.scheme == "https" && u.host?.contains('.') == true && u.userInfo == null
    }

    private fun text(v: String, field: String, max: Int): String {
        val t = v.trim()
        if (t.isEmpty() || t.length > max || t.any { it.isISOControl() }) throw InvalidInputException("$field must have 1-$max characters")
        return t
    }

    private fun sha256(v: String): String = MessageDigest.getInstance("SHA-256").digest(v.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun hash(i: NewObligation): String = MessageDigest.getInstance("SHA-256")
        .digest(listOf(i.reference, i.payerName, i.payerEmail, i.concept, i.amountCents, i.vatPercent, i.dueDate).plus(i.buyer?.let { listOf(it.idType, it.idNumber, it.name, it.address) }.orEmpty()).plus(listOfNotNull(i.returnUrl)).joinToString("\u0000").toByteArray())
        .joinToString("") { "%02x".format(it) }

    private companion object {
        val EMAIL = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        const val MAX_CENTS = 100_000_000L // USD 1.000.000
        const val MAX_IMPORT = 500
    }
}
