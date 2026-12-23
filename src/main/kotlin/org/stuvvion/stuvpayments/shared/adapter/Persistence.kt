package org.stuvvion.stuvpayments.shared.adapter

import io.r2dbc.spi.Readable
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.transaction.reactive.TransactionalOperator
import org.springframework.transaction.reactive.executeAndAwait
import org.stuvvion.stuvpayments.shared.application.TransactionRunner

class R2dbcTransactionRunner(private val operator: TransactionalOperator) : TransactionRunner {
    override suspend fun <T> inTransaction(block: suspend () -> T): T = operator.executeAndAwait { block() }
}

fun Instant.utc(): OffsetDateTime = atOffset(ZoneOffset.UTC)
fun Readable.instantOrNull(name: String): Instant? = get(name, OffsetDateTime::class.java)?.toInstant()
fun Readable.instant(name: String): Instant = instantOrNull(name)!!
fun Readable.uuid(name: String): UUID = get(name, UUID::class.java)!!
fun Readable.textOrNull(name: String): String? = get(name, String::class.java)
fun Readable.text(name: String): String = textOrNull(name)!!
fun Readable.longOrNull(name: String): Long? = get(name, Long::class.javaObjectType)
fun Readable.long(name: String): Long = longOrNull(name)!!
fun Readable.bool(name: String): Boolean = get(name, Boolean::class.javaObjectType)!!

/** R2DBC exige el tipo al enlazar NULL. */
inline fun <reified T : Any> DatabaseClient.GenericExecuteSpec.bindOrNull(name: String, value: T?): DatabaseClient.GenericExecuteSpec =
    if (value == null) bindNull(name, T::class.javaObjectType) else bind(name, value)
