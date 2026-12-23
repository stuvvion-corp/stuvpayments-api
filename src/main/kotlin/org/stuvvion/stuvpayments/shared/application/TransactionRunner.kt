package org.stuvvion.stuvpayments.shared.application

interface TransactionRunner {
    suspend fun <T> inTransaction(block: suspend () -> T): T
}
