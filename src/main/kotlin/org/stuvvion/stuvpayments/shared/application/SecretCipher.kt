package org.stuvvion.stuvpayments.shared.application

/** Cifrado con clave externa a la base. [context] ata el valor a su dueño: copiado a otra organización no se descifra. */
interface SecretCipher {
    fun encrypt(plain: String, context: String): String
    fun decrypt(cipher: String, context: String): String
}
