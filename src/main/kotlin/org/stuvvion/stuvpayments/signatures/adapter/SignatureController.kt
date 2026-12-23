package org.stuvvion.stuvpayments.signatures.adapter

import java.time.Instant
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.stuvvion.stuvpayments.shared.adapter.organizationId
import org.stuvvion.stuvpayments.signatures.application.SignatureService
import org.stuvvion.stuvpayments.signatures.domain.Signature

data class StatementResponse(val statement: String)
/** [image]: PNG en base64. [statement]: el texto que se mostró al firmar. */
class SignatureRequest(val signerName: String, val signerDocument: String, val statement: String, val image: ByteArray)
class SignatureResponse(val id: UUID, val signerName: String, val signerDocument: String, val statement: String, val image: ByteArray, val evidenceHash: String, val capturedAt: Instant)

/** Cualquier miembro de la organización puede pedir la firma: suele hacerlo quien atiende. Queda registrado quién la tomó. */
@RestController
@RequestMapping("/api/v1/obligations/{id}/signatures")
class SignatureController(private val signatures: SignatureService) {
    @GetMapping("/statement")
    suspend fun statement(auth: Authentication, @PathVariable id: UUID) = StatementResponse(signatures.statement(auth.organizationId(), id))

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun capture(auth: Authentication, @PathVariable id: UUID, @RequestBody b: SignatureRequest): SignatureResponse =
        signatures.capture(auth.organizationId(), id, b.signerName, b.signerDocument, b.statement, b.image, auth.name).view()

    @GetMapping
    suspend fun list(auth: Authentication, @PathVariable id: UUID): List<SignatureResponse> = signatures.list(auth.organizationId(), id).map { it.view() }

    private fun Signature.view() = SignatureResponse(id, signerName, signerDocument, statement, image, evidenceHash, capturedAt)
}
