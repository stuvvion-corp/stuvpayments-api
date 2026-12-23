package org.stuvvion.stuvpayments.ledger.api

import java.time.Instant
import java.util.UUID

enum class LedgerAccount {
    /** Lo que el pagador debe al cliente. */ PAYER_RECEIVABLE,
    /** Ingresos por cobrar del cliente. */ CLIENT_INCOME,
    /** Lo que Nuvei debe abonar al cliente. */ PROVIDER_RECEIVABLE,
    /** Lo abonado en el banco del cliente. */ CLIENT_BANK,
    /** Lo que el cliente cobró por su cuenta: efectivo, transferencia u otro medio. */ CLIENT_DIRECT,
    /** Comisiones y retenciones descontadas del abono. */ PROVIDER_DEDUCTIONS,
    /** Devoluciones al pagador. */ REFUNDS,
    /** Dinero recibido de más, por devolver al pagador. */ PAYER_CREDIT,
}

enum class EntryKind { OBLIGATION_ISSUED, OBLIGATION_CANCELLED, PAYMENT_APPROVED, PAYMENT_REVERSED, PAYMENT_SETTLED }

/** Debe si [cents] es positivo, haber si es negativo. */
data class Posting(val account: LedgerAccount, val cents: Long)

data class AccountBalance(val account: LedgerAccount, val debit: Long, val credit: Long)

interface LedgerApi {
    /** Se llama dentro de la transacción del hecho que registra. Un mismo hecho no se asienta dos veces: la base lo rechaza. */
    suspend fun post(organizationId: UUID, kind: EntryKind, sourceId: UUID, at: Instant, postings: List<Posting>)
}
