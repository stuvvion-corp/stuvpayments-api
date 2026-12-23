package org.stuvvion.stuvpayments.collections.adapter.nuvei

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Autenticación de Paymentez en ambos sentidos. */
object NuveiAuth {
    /** `Auth-Token`: base64("APP-CODE;UNIX-SECONDS;sha256hex(app_key + unix_seconds)"). Caduca en segundos: se crea por petición. */
    fun token(appCode: String, appKey: String, epochSeconds: Long): String {
        val hash = MessageDigest.getInstance("SHA-256").digest((appKey + epochSeconds).toByteArray()).hex()
        return Base64.getEncoder().encodeToString("$appCode;$epochSeconds;$hash".toByteArray())
    }

    /** `stoken` del aviso: HMAC-SHA256. El algoritmo antiguo (MD5) no se acepta: si la cuenta aún lo usa, hay que pedir el cambio a Nuvei. */
    fun stoken(transactionId: String, appCode: String, userId: String, appKey: String): String =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(appKey.toByteArray(), "HmacSHA256")) }.doFinal("${transactionId}_${appCode}_$userId".toByteArray()).hex()

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}
