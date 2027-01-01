package org.stuvvion.stuvpayments.accounts.domain

import java.time.Instant
import java.util.UUID

enum class GatewayEnvironment { TEST, LIVE }

/** Cuenta del cliente en una pasarela. [displayName] es el nombre que ve quien paga. [secretCipher] y [extraCipher] están cifrados. */
data class GatewayAccount(
    val id: UUID, val organizationId: UUID, val provider: String, val displayName: String, val environment: GatewayEnvironment,
    val publicKey: String, val secretCipher: String, val extraCipher: String?, val enabled: Boolean, val updatedAt: Instant,
)

/** Dónde se guarda cada campo: [PUBLIC] se muestra, [SECRET] y [EXTRA] se cifran; un secreto nunca se devuelve. */
enum class FieldKind { PUBLIC, SECRET, EXTRA }

class GatewayField(val name: String, val label: String, val kind: FieldKind, val hidden: Boolean = kind == FieldKind.SECRET, val hint: String = "")

class GatewayType(val provider: String, val name: String, val description: String, val fields: List<GatewayField>) {
    /** Clave de este conector en el catálogo de Management. */
    val catalogKey get() = "pasarela-$provider"

    companion object {
        val NUVEI = GatewayType("nuvei", "Nuvei", "Tarjetas en Ecuador con tu afiliación a Nuvei (LinkToPay).", listOf(
            GatewayField("appCode", "App code", FieldKind.PUBLIC), GatewayField("appKey", "App key", FieldKind.SECRET),
        ))
        val PLACETOPAY = GatewayType("placetopay", "PlacetoPay", "Checkout de PlacetoPay (Evertec).", listOf(
            GatewayField("login", "Login", FieldKind.PUBLIC), GatewayField("secretKey", "Secret key", FieldKind.SECRET),
            GatewayField("baseUrl", "Dirección del servicio", FieldKind.EXTRA, hint = "La que te entrega PlacetoPay, por ejemplo https://checkout-test.placetopay.ec"),
        ))
        val PAYPAL = GatewayType("paypal", "PayPal", "Pagos con PayPal y tarjeta desde la página de PayPal.", listOf(
            GatewayField("clientId", "Client ID", FieldKind.PUBLIC), GatewayField("secret", "Secret", FieldKind.SECRET),
            GatewayField("webhookId", "Webhook ID", FieldKind.EXTRA, hint = "Aparece al registrar en PayPal la dirección de avisos de abajo"),
        ))
        val STRIPE = GatewayType("stripe", "Stripe", "Stripe Checkout. Requiere una cuenta de Stripe en un país que Stripe admita.", listOf(
            GatewayField("publishableKey", "Publishable key", FieldKind.PUBLIC), GatewayField("secretKey", "Secret key", FieldKind.SECRET),
            GatewayField("webhookSecret", "Signing secret del webhook", FieldKind.EXTRA, hidden = true, hint = "Aparece al registrar en Stripe la dirección de avisos de abajo"),
        ))
        val ALL = listOf(NUVEI, PLACETOPAY, PAYPAL, STRIPE)
        fun of(provider: String) = ALL.firstOrNull { it.provider == provider }
    }
}
