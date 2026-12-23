package org.stuvvion.stuvpayments.accounts.adapter

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.stuvvion.stuvpayments.accounts.application.SecretCipher

/** AES-256-GCM con IV aleatorio por valor. Formato: base64(iv || cifrado+tag). La clave vive en el entorno, nunca en la base de datos. */
class AesGcmSecretCipher(masterKeyBase64: String) : SecretCipher {
    private val random = SecureRandom()
    private val key: SecretKeySpec = run {
        val bytes = runCatching { Base64.getDecoder().decode(masterKeyBase64.trim()) }.getOrNull()
        require(bytes?.size == 32) { "CREDENTIALS_KEY must be 32 bytes in base64 (openssl rand -base64 32)" }
        SecretKeySpec(bytes, "AES")
    }

    override fun encrypt(plain: String, context: String): String {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        return Base64.getEncoder().encodeToString(iv + cipher(Cipher.ENCRYPT_MODE, iv, context).doFinal(plain.toByteArray()))
    }

    override fun decrypt(cipher: String, context: String): String {
        val all = Base64.getDecoder().decode(cipher)
        return String(cipher(Cipher.DECRYPT_MODE, all.copyOf(IV_BYTES), context).doFinal(all, IV_BYTES, all.size - IV_BYTES))
    }

    private fun cipher(mode: Int, iv: ByteArray, context: String): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(128, iv)); updateAAD(context.toByteArray()) }

    private companion object { const val IV_BYTES = 12 }
}
