package org.stuvvion.stuvpayments.signatures.adapter

import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.shared.adapter.*
import org.stuvvion.stuvpayments.signatures.application.SignatureRepository
import org.stuvvion.stuvpayments.signatures.domain.Signature

class R2dbcSignatureRepository(private val db: DatabaseClient) : SignatureRepository {
    override suspend fun insert(s: Signature) {
        db.sql(
            """INSERT INTO signature (id, org_id, obligation_id, signer_name, signer_document, statement, image, evidence_hash, captured_by, captured_at)
               VALUES (:id, :org, :obligation, :name, :document, :statement, :image, :hash, :by, :at)""",
        ).bind("id", s.id).bind("org", s.organizationId).bind("obligation", s.obligationId).bind("name", s.signerName).bind("document", s.signerDocument).bind("statement", s.statement)
            .bind("image", s.image).bind("hash", s.evidenceHash).bind("by", s.capturedBy).bind("at", s.capturedAt.utc()).fetch().awaitRowsUpdated()
    }

    override suspend fun erase(obligationId: UUID) {
        db.sql("UPDATE signature SET signer_name = '', signer_document = '', statement = '', image = '' WHERE obligation_id = :id").bind("id", obligationId).fetch().awaitRowsUpdated()
    }

    override suspend fun signedBy(organizationId: UUID, document: String): List<UUID> =
        db.sql("SELECT DISTINCT obligation_id FROM signature WHERE org_id = :org AND upper(signer_document) = upper(:document)").bind("org", organizationId).bind("document", document)
            .map { r, _ -> r.uuid("obligation_id") }.flow().toList()

    override suspend fun list(organizationId: UUID, obligationId: UUID): List<Signature> =
        db.sql("SELECT * FROM signature WHERE org_id = :org AND obligation_id = :id ORDER BY captured_at").bind("org", organizationId).bind("id", obligationId).map { r, _ ->
            Signature(r.uuid("id"), r.uuid("org_id"), r.uuid("obligation_id"), r.text("signer_name"), r.text("signer_document"), r.text("statement"),
                r.get("image", ByteArray::class.java)!!, r.text("evidence_hash"), r.text("captured_by"), r.instant("captured_at"))
        }.flow().toList()
}
