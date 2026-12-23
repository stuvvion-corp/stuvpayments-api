package org.stuvvion.stuvcollect.shared.application

interface TransactionRunner {
    suspend fun <T> inTransaction(block: suspend () -> T): T
}
