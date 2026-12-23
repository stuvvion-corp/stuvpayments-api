package org.stuvvion.stuvcollect.config

import java.time.Clock
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.transaction.reactive.TransactionalOperator
import org.springframework.web.reactive.function.client.WebClient
import org.stuvvion.stuvcollect.accounts.adapter.AesGcmSecretCipher
import org.stuvvion.stuvcollect.accounts.adapter.R2dbcNuveiAccountRepository
import org.stuvvion.stuvcollect.accounts.application.NuveiAccountService
import org.stuvvion.stuvcollect.collections.adapter.nuvei.NuveiGateway
import org.stuvvion.stuvcollect.collections.adapter.persistence.R2dbcCollectionRepository
import org.stuvvion.stuvcollect.collections.application.LinkGateway
import org.stuvvion.stuvcollect.collections.application.NoticeVerifier
import org.stuvvion.stuvcollect.collections.application.ObligationService
import org.stuvvion.stuvcollect.collections.application.PaymentLinkService
import org.stuvvion.stuvcollect.collections.application.PaymentService
import org.stuvvion.stuvcollect.ledger.adapter.R2dbcLedgerRepository
import org.stuvvion.stuvcollect.ledger.application.LedgerService
import org.stuvvion.stuvcollect.settlements.adapter.R2dbcSettlementRepository
import org.stuvvion.stuvcollect.settlements.application.SettlementService
import org.stuvvion.stuvcollect.shared.adapter.R2dbcTransactionRunner
import org.stuvvion.stuvcollect.shared.application.TransactionRunner
import reactor.netty.http.client.HttpClient

@Configuration
class WiringConfig {
    @Bean fun clock(): Clock = Clock.systemUTC()
    @Bean fun transactionRunner(op: TransactionalOperator): TransactionRunner = R2dbcTransactionRunner(op)

    @Bean fun nuveiAccountService(db: DatabaseClient, clock: Clock, @Value("\${stuvcollect.credentials-key}") key: String) =
        NuveiAccountService(R2dbcNuveiAccountRepository(db), AesGcmSecretCipher(key), clock)

    /** Reactor Netty reenvía por su cuenta una petición si la conexión se corta: aquí crearía un segundo enlace. */
    @Bean fun nuveiGateway(builder: WebClient.Builder, clock: Clock, @Value("\${stuvcollect.nuvei.test-url}") test: String, @Value("\${stuvcollect.nuvei.live-url}") live: String) =
        NuveiGateway(builder.clone().clientConnector(ReactorClientHttpConnector(HttpClient.create().disableRetry(true))).build(), test, live, clock)

    @Bean fun ledgerService(db: DatabaseClient) = LedgerService(R2dbcLedgerRepository(db))
    @Bean fun obligationService(db: DatabaseClient, ledger: LedgerService, tx: TransactionRunner, clock: Clock) = ObligationService(R2dbcCollectionRepository(db), ledger, tx, clock)

    @Bean fun paymentLinkService(
        db: DatabaseClient, accounts: NuveiAccountService, gateway: LinkGateway, tx: TransactionRunner, clock: Clock, @Value("\${stuvcollect.public-url}") publicUrl: String,
    ) = PaymentLinkService(R2dbcCollectionRepository(db), accounts, gateway, tx, clock, publicUrl)

    @Bean fun paymentService(db: DatabaseClient, accounts: NuveiAccountService, verifier: NoticeVerifier, ledger: LedgerService, tx: TransactionRunner, clock: Clock) =
        PaymentService(R2dbcCollectionRepository(db), accounts, verifier, ledger, tx, clock)

    @Bean fun settlementService(db: DatabaseClient, payments: PaymentService, tx: TransactionRunner, clock: Clock) = SettlementService(R2dbcSettlementRepository(db), payments, tx, clock)
}
