package org.stuvvion.stuvpayments.signatures.domain

import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

class Signature(
    val id: UUID, val organizationId: UUID, val obligationId: UUID, val signerName: String, val signerDocument: String, val statement: String, val image: ByteArray,
    val evidenceHash: String, val capturedBy: String, val capturedAt: Instant,
) {
    companion object {
        fun evidence(id: UUID, obligationId: UUID, name: String, document: String, statement: String, image: ByteArray, by: String, at: Instant): String {
            val sha = MessageDigest.getInstance("SHA-256")
            for (part in listOf(id.toString(), obligationId.toString(), name, document, statement, by, at.toString())) sha.update((part + "\u0000").toByteArray())
            return sha.digest(image).joinToString("") { "%02x".format(it) }
        }
    }
}
