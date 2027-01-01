package org.stuvvion.stuvpayments.config

import java.time.Clock
import java.util.UUID
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.transaction.reactive.TransactionalOperator
import org.springframework.web.reactive.function.client.WebClient
import org.stuvvion.stuvpayments.access.adapter.AccessScheduleFilter
import org.stuvvion.stuvpayments.access.adapter.R2dbcAccessRepository
import org.stuvvion.stuvpayments.access.adapter.R2dbcApiKeyRepository
import org.stuvvion.stuvpayments.access.application.AccessService
import org.stuvvion.stuvpayments.access.application.ApiKeyService
import org.stuvvion.stuvpayments.accounts.adapter.ManagementCatalog
import org.stuvvion.stuvpayments.accounts.adapter.R2dbcGatewayAccountRepository
import org.stuvvion.stuvpayments.accounts.application.GatewayAccountService
import org.stuvvion.stuvpayments.ai.adapter.BedrockTextModel
import org.stuvvion.stuvpayments.ai.adapter.ManagementAiPlan
import org.stuvvion.stuvpayments.ai.adapter.R2dbcTokenRepository
import org.stuvvion.stuvpayments.ai.adapter.UsageScheduler
import org.stuvvion.stuvpayments.ai.application.AssistantService
import org.stuvvion.stuvpayments.ai.application.TextModel
import org.stuvvion.stuvpayments.ai.application.TokenService
import org.stuvvion.stuvpayments.audit.adapter.AlertScheduler
import org.stuvvion.stuvpayments.audit.adapter.AuditFilter
import org.stuvvion.stuvpayments.audit.adapter.R2dbcAlertRepository
import org.stuvvion.stuvpayments.audit.adapter.R2dbcAuditRepository
import org.stuvvion.stuvpayments.audit.application.AlertService
import org.stuvvion.stuvpayments.audit.application.AuditService
import org.stuvvion.stuvpayments.availability.adapter.R2dbcUptimeRepository
import org.stuvvion.stuvpayments.availability.adapter.UptimeScheduler
import org.stuvvion.stuvpayments.availability.application.AvailabilityService
import org.stuvvion.stuvpayments.claims.adapter.R2dbcClaimRepository
import org.stuvvion.stuvpayments.claims.application.ClaimService
import org.stuvvion.stuvpayments.collections.adapter.gateway.GatewayHttp
import org.stuvvion.stuvpayments.collections.adapter.gateway.GatewayRouter
import org.stuvvion.stuvpayments.collections.adapter.gateway.PayPalGateway
import org.stuvvion.stuvpayments.collections.adapter.gateway.PlacetoPayGateway
import org.stuvvion.stuvpayments.collections.adapter.gateway.StripeGateway
import org.stuvvion.stuvpayments.collections.adapter.nuvei.NuveiGateway
import org.stuvvion.stuvpayments.collections.adapter.nuvei.NuveiUrls
import org.stuvvion.stuvpayments.collections.adapter.persistence.R2dbcCollectionRepository
import org.stuvvion.stuvpayments.collections.adapter.persistence.R2dbcPersonalDataRepository
import org.stuvvion.stuvpayments.collections.adapter.web.PersonalDataScheduler
import org.stuvvion.stuvpayments.collections.api.PersonalDataHolder
import org.stuvvion.stuvpayments.collections.api.ReceivableListener
import org.stuvvion.stuvpayments.collections.application.ObligationService
import org.stuvvion.stuvpayments.collections.application.PaymentLinkService
import org.stuvvion.stuvpayments.collections.application.PaymentService
import org.stuvvion.stuvpayments.collections.application.PersonalDataService
import org.stuvvion.stuvpayments.collections.application.ReceivablesFacade
import org.stuvvion.stuvpayments.collections.application.ReportService
import org.stuvvion.stuvpayments.disbursements.adapter.R2dbcDisbursementRepository
import org.stuvvion.stuvpayments.disbursements.application.DisbursementService
import org.stuvvion.stuvpayments.invoicing.adapter.InvoiceScheduler
import org.stuvvion.stuvpayments.invoicing.adapter.R2dbcCreditNoteRepository
import org.stuvvion.stuvpayments.invoicing.adapter.R2dbcInvoiceRepository
import org.stuvvion.stuvpayments.invoicing.adapter.StuvvionInvoiceIssuer
import org.stuvvion.stuvpayments.invoicing.application.CreditNoteService
import org.stuvvion.stuvpayments.invoicing.application.InvoiceIssuer
import org.stuvvion.stuvpayments.invoicing.application.InvoiceQueue
import org.stuvvion.stuvpayments.invoicing.application.InvoicingService
import org.stuvvion.stuvpayments.ledger.adapter.R2dbcLedgerRepository
import org.stuvvion.stuvpayments.ledger.application.LedgerService
import org.stuvvion.stuvpayments.partners.adapter.R2dbcPartnerRepository
import org.stuvvion.stuvpayments.partners.application.PartnerService
import org.stuvvion.stuvpayments.points.adapter.PointScheduler
import org.stuvvion.stuvpayments.points.adapter.R2dbcPointRepository
import org.stuvvion.stuvpayments.points.application.PointService
import org.stuvvion.stuvpayments.receipts.adapter.R2dbcReceiptRepository
import org.stuvvion.stuvpayments.receipts.adapter.ReceiptScheduler
import org.stuvvion.stuvpayments.receipts.application.ReceiptQueue
import org.stuvvion.stuvpayments.receipts.application.ReceiptService
import org.stuvvion.stuvpayments.reminders.adapter.R2dbcReminderRepository
import org.stuvvion.stuvpayments.reminders.adapter.ReminderScheduler
import org.stuvvion.stuvpayments.reminders.application.ReminderService
import org.stuvvion.stuvpayments.remittance.adapter.R2dbcRemittanceRepository
import org.stuvvion.stuvpayments.remittance.adapter.SimulatedRemittanceProvider
import org.stuvvion.stuvpayments.remittance.application.RemittanceService
import org.stuvvion.stuvpayments.settlements.adapter.R2dbcSettlementRepository
import org.stuvvion.stuvpayments.settlements.application.SettlementService
import org.stuvvion.stuvpayments.shared.adapter.AesGcmSecretCipher
import org.stuvvion.stuvpayments.shared.adapter.ErrorAlerts
import org.stuvvion.stuvpayments.shared.adapter.ManagementTokens
import org.stuvvion.stuvpayments.shared.adapter.R2dbcTransactionRunner
import org.stuvvion.stuvpayments.shared.adapter.ResendMailSender
import org.stuvvion.stuvpayments.shared.application.MailSender
import org.stuvvion.stuvpayments.shared.application.SecretCipher
import org.stuvvion.stuvpayments.shared.application.TransactionRunner
import org.stuvvion.stuvpayments.signatures.adapter.R2dbcSignatureRepository
import org.stuvvion.stuvpayments.signatures.application.SignatureService
import org.stuvvion.stuvpayments.webhooks.adapter.HttpWebhookSender
import org.stuvvion.stuvpayments.webhooks.adapter.R2dbcWebhookRepository
import org.stuvvion.stuvpayments.webhooks.adapter.WebhookScheduler
import org.stuvvion.stuvpayments.webhooks.application.WebhookQueue
import org.stuvvion.stuvpayments.webhooks.application.WebhookService
import reactor.netty.http.client.HttpClient

@Configuration
@EnableScheduling
class WiringConfig {
    @Bean fun clock(): Clock = Clock.systemUTC()
    @Bean fun transactionRunner(op: TransactionalOperator): TransactionRunner = R2dbcTransactionRunner(op)

    @Bean fun secretCipher(@Value("\${stuvpayments.credentials-key}") key: String): SecretCipher = AesGcmSecretCipher(key)
    @Bean fun gatewayAccountService(db: DatabaseClient, tx: TransactionRunner, clock: Clock, cipher: SecretCipher) =
        GatewayAccountService(R2dbcGatewayAccountRepository(db), cipher, tx, clock)

    /** Reactor Netty reenvía por su cuenta una petición si la conexión se corta: aquí crearía un segundo enlace o repetiría un reembolso. */
    @Bean fun gatewayRouter(
        builder: WebClient.Builder, clock: Clock, @Value("\${stuvpayments.nuvei.test-url}") test: String, @Value("\${stuvpayments.nuvei.live-url}") live: String,
        @Value("\${stuvpayments.nuvei.refund-test-url}") refundTest: String, @Value("\${stuvpayments.nuvei.refund-live-url}") refundLive: String,
        @Value("\${stuvpayments.stripe.url}") stripe: String, @Value("\${stuvpayments.paypal.test-url}") paypalTest: String, @Value("\${stuvpayments.paypal.live-url}") paypalLive: String,
    ): GatewayRouter {
        val web = builder.clone().clientConnector(ReactorClientHttpConnector(HttpClient.create().disableRetry(true))).build()
        return GatewayRouter(
            listOf(
                NuveiGateway(web, NuveiUrls(test, refundTest), NuveiUrls(live, refundLive), clock),
                PlacetoPayGateway(GatewayHttp(web, "placetopay"), clock),
                PayPalGateway(GatewayHttp(web, "paypal"), paypalTest, paypalLive),
                StripeGateway(GatewayHttp(web, "stripe"), stripe, clock),
            ),
        )
    }

    @Bean fun managementCatalog(builder: WebClient.Builder, tokens: ManagementTokens, @Value("\${stuvpayments.management.url}") management: String) =
        ManagementCatalog(builder.clone().build(), management.trimEnd('/'), tokens)

    @Bean fun ledgerService(db: DatabaseClient) = LedgerService(R2dbcLedgerRepository(db))
    @Bean fun obligationService(db: DatabaseClient, ledger: LedgerService, tx: TransactionRunner, clock: Clock) = ObligationService(R2dbcCollectionRepository(db), ledger, tx, clock)

    @Bean fun accessService(db: DatabaseClient, clock: Clock) = AccessService(R2dbcAccessRepository(db), clock)
    @Bean fun apiKeyService(db: DatabaseClient, clock: Clock) = ApiKeyService(R2dbcApiKeyRepository(db), clock)
    @Bean fun auditService(db: DatabaseClient, access: AccessService, clock: Clock) = AuditService(R2dbcAuditRepository(db), access, clock)
    @Bean fun alertService(db: DatabaseClient, audit: AuditService, mail: MailSender, clock: Clock) = AlertService(R2dbcAlertRepository(db), audit, mail, clock)
    @Bean fun alertScheduler(alerts: AlertService) = AlertScheduler(alerts)
    @Bean fun availabilityService(db: DatabaseClient, clock: Clock) = AvailabilityService(R2dbcUptimeRepository(db), clock)
    @Bean fun uptimeScheduler(availability: AvailabilityService) = UptimeScheduler(availability)
    @Bean fun auditFilter(audit: AuditService) = AuditFilter(audit)
    @Bean fun accessScheduleFilter(access: AccessService) = AccessScheduleFilter(access)
    @Bean fun signatureService(db: DatabaseClient, obligations: ObligationService, clock: Clock) = SignatureService(R2dbcSignatureRepository(db), obligations, clock)

    @Bean fun paymentLinkService(
        db: DatabaseClient, accounts: GatewayAccountService, gateway: GatewayRouter, tx: TransactionRunner, clock: Clock, @Value("\${stuvpayments.public-url}") publicUrl: String,
    ) = PaymentLinkService(R2dbcCollectionRepository(db), accounts, gateway, tx, clock, publicUrl)

    @Bean fun paymentService(db: DatabaseClient, accounts: GatewayAccountService, gateway: GatewayRouter, ledger: LedgerService, tx: TransactionRunner, clock: Clock, listeners: List<ReceivableListener>) =
        PaymentService(R2dbcCollectionRepository(db), accounts, gateway, ledger, tx, clock, listeners, gateway)

    @Bean fun reportService(db: DatabaseClient, clock: Clock) = ReportService(R2dbcCollectionRepository(db), clock)
    @Bean fun settlementService(db: DatabaseClient, payments: PaymentService, tx: TransactionRunner, clock: Clock) = SettlementService(R2dbcSettlementRepository(db), payments, tx, clock)

    @Bean fun pointService(db: DatabaseClient, obligations: ObligationService, accounts: GatewayAccountService, clock: Clock, @Value("\${stuvpayments.public-url}") publicUrl: String) =
        PointService(R2dbcPointRepository(db), obligations, accounts, clock, publicUrl)

    @Bean fun pointScheduler(points: PointService) = PointScheduler(points)

    /** Solo existe el operador simulado; vacío (por defecto) deja las remesas apagadas. */
    @Bean fun remittanceService(db: DatabaseClient, cipher: SecretCipher, tx: TransactionRunner, clock: Clock, @Value("\${stuvpayments.remittance.provider}") provider: String): RemittanceService {
        require(provider.isEmpty() || provider == "simulator") { "REMITTANCE_PROVIDER must be empty or simulator" }
        return RemittanceService(R2dbcRemittanceRepository(db, cipher), if (provider.isEmpty()) null else SimulatedRemittanceProvider(clock), tx, clock)
    }

    /** Quién es socio lo decide quien opera la plataforma: identificadores de organización separados por comas. */
    @Bean fun partnerService(db: DatabaseClient, receivables: ReceivablesFacade, tx: TransactionRunner, clock: Clock, @Value("\${stuvpayments.partners.org-ids}") ids: String) =
        PartnerService(R2dbcPartnerRepository(db), receivables, tx, clock, ids.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(UUID::fromString).toSet())

    @Bean fun disbursementService(db: DatabaseClient, cipher: SecretCipher, tx: TransactionRunner, clock: Clock) = DisbursementService(R2dbcDisbursementRepository(db, cipher), tx, clock)

    @Bean fun receivablesFacade(db: DatabaseClient, obligations: ObligationService, links: PaymentLinkService, accounts: GatewayAccountService) =
        ReceivablesFacade(R2dbcCollectionRepository(db), obligations, links, accounts)

    /** La cuenta de servicio de la app en Management: facturas en nombre de cada organización, plan y consumo de IA. */
    @Bean fun managementTokens(
        builder: WebClient.Builder, clock: Clock, @Value("\${stuvpayments.management.url}") management: String,
        @Value("\${stuvpayments.management.client-id}") clientId: String, @Value("\${stuvpayments.management.client-secret}") secret: String,
    ) = ManagementTokens(builder.clone().build(), management.trimEnd('/'), clientId, secret, clock)

    @Bean fun aiPlan(builder: WebClient.Builder, clock: Clock, tokens: ManagementTokens, @Value("\${stuvpayments.management.url}") management: String) =
        ManagementAiPlan(builder.clone().build(), management.trimEnd('/'), tokens, clock)

    @Bean fun tokenService(db: DatabaseClient, plan: ManagementAiPlan, tx: TransactionRunner, clock: Clock) = TokenService(R2dbcTokenRepository(db), plan, plan, tx, clock)
    @Bean fun usageScheduler(tokens: TokenService) = UsageScheduler(tokens)

    @Bean fun textModel(@Value("\${stuvpayments.ai.model}") model: String, @Value("\${stuvpayments.ai.region}") region: String, @Value("\${stuvpayments.ai.endpoint}") endpoint: String) =
        BedrockTextModel(model, region, endpoint)

    @Bean fun assistantService(receivables: ReceivablesFacade, tokens: TokenService, model: TextModel, clock: Clock) = AssistantService(receivables, tokens, model, clock)

    @Bean fun mailSender(builder: WebClient.Builder, @Value("\${stuvpayments.mail.resend-api-key}") key: String, @Value("\${stuvpayments.mail.from}") from: String, @Value("\${stuvpayments.mail.resend-url}") url: String) =
        ResendMailSender(builder.clone().build(), url, key, from)

    @Bean fun errorAlerts(mail: MailSender, @Value("\${stuvpayments.operations.email:}") to: String, clock: Clock) = ErrorAlerts(mail, to.trim(), clock)

    @Bean fun claimService(db: DatabaseClient, receivables: ReceivablesFacade, mail: MailSender, tx: TransactionRunner, clock: Clock) = ClaimService(R2dbcClaimRepository(db), receivables, mail, tx, clock)

    @Bean fun reminderService(db: DatabaseClient, receivables: ReceivablesFacade, accounts: GatewayAccountService, mail: MailSender, tx: TransactionRunner, clock: Clock) =
        ReminderService(R2dbcReminderRepository(db), receivables, accounts, mail, tx, clock)

    /** Sin reintentos automáticos de red: los decide la cola. */
    @Bean fun invoiceIssuer(
        builder: WebClient.Builder, tokens: ManagementTokens, @Value("\${stuvpayments.invoicing.url}") url: String,
    ): InvoiceIssuer {
        val web = builder.clone().codecs { it.defaultCodecs().maxInMemorySize(5 * 1024 * 1024) }.clientConnector(ReactorClientHttpConnector(HttpClient.create().disableRetry(true))).build()
        return StuvvionInvoiceIssuer(web, url.trimEnd('/'), tokens)
    }

    @Bean fun invoiceQueue(db: DatabaseClient, issuer: InvoiceIssuer) = InvoiceQueue(R2dbcInvoiceRepository(db), issuer)
    @Bean fun invoicingService(db: DatabaseClient, receivables: ReceivablesFacade, issuer: InvoiceIssuer, tx: TransactionRunner, clock: Clock) =
        InvoicingService(R2dbcInvoiceRepository(db), receivables, issuer, tx, clock)
    @Bean fun creditNoteService(db: DatabaseClient, issuer: InvoiceIssuer, tx: TransactionRunner, clock: Clock) =
        CreditNoteService(R2dbcCreditNoteRepository(db), R2dbcInvoiceRepository(db), issuer, tx, clock)
    @Bean fun invoiceScheduler(invoicing: InvoicingService, creditNotes: CreditNoteService) = InvoiceScheduler(invoicing, creditNotes)

    @Bean fun webhookQueue(db: DatabaseClient) = WebhookQueue(R2dbcWebhookRepository(db))
    @Bean fun webhookService(db: DatabaseClient, builder: WebClient.Builder, cipher: SecretCipher, clock: Clock, @Value("\${stuvpayments.webhooks.allow-local}") allowLocal: Boolean) =
        WebhookService(R2dbcWebhookRepository(db), HttpWebhookSender(builder.clone(), allowLocal), cipher, clock, allowLocal)
    @Bean fun webhookScheduler(webhooks: WebhookService) = WebhookScheduler(webhooks)

    @Bean fun personalDataService(db: DatabaseClient, holders: List<PersonalDataHolder>, tx: TransactionRunner, clock: Clock) = PersonalDataService(R2dbcPersonalDataRepository(db), holders, tx, clock)
    @Bean fun personalDataScheduler(personal: PersonalDataService) = PersonalDataScheduler(personal)

    @Bean fun receiptQueue(db: DatabaseClient, mail: MailSender, clock: Clock) = ReceiptQueue(R2dbcReceiptRepository(db), mail, clock)
    @Bean fun receiptService(db: DatabaseClient, receivables: ReceivablesFacade, mail: MailSender, clock: Clock) = ReceiptService(R2dbcReceiptRepository(db), receivables, mail, clock)
    @Bean fun receiptScheduler(receipts: ReceiptService) = ReceiptScheduler(receipts)
    @Bean fun reminderScheduler(reminders: ReminderService) = ReminderScheduler(reminders)
}
