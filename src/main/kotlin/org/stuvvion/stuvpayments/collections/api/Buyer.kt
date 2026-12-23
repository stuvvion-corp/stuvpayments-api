package org.stuvvion.stuvpayments.collections.api

enum class BuyerIdType { RUC, CEDULA, PASSPORT, FOREIGN }

/** A nombre de quién va la factura. Puede no ser quien paga. */
data class Buyer(val idType: BuyerIdType, val idNumber: String, val name: String, val address: String?)
