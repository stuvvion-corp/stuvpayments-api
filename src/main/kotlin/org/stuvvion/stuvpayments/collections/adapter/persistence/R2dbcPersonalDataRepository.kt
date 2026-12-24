package org.stuvvion.stuvpayments.collections.adapter.persistence

import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.toList
import org.springframework.r2dbc.core.DatabaseClient
import org.springframework.r2dbc.core.awaitRowsUpdated
import org.springframework.r2dbc.core.flow
import org.stuvvion.stuvpayments.collections.application.PersonalDataRepository
import org.stuvvion.stuvpayments.collections.application.PersonalRecord
import org.stuvvion.stuvpayments.shared.adapter.*

class R2dbcPersonalDataRepository(private val db: DatabaseClient) : PersonalDataRepository {
    override suspend fun find(organizationId: UUID, identifier: String, also: Collection<UUID>): List<PersonalRecord> = db.sql(
        """SELECT o.id, o.status, (SELECT max(greatest(p.approved_at, p.reversed_at, p.settled_at) AT TIME ZONE 'America/Guayaquil')::date FROM payment p WHERE p.obligation_id = o.id) AS last_movement
             FROM obligation o WHERE o.org_id = :org AND (lower(o.payer_email) = lower(:identifier) OR o.buyer_id = upper(:identifier) OR o.id = ANY(:also)) AND o.erased_at IS NULL FOR UPDATE OF o""",
    ).bind("org", organizationId).bind("identifier", identifier).bind("also", also.toTypedArray()).map { r, _ -> PersonalRecord(r.uuid("id"), r.text("status") == "PENDING", r.get("last_movement", LocalDate::class.java)) }.flow().toList()

    /** La referencia y el concepto los escribe la organización y pueden llevar una cédula o un nombre. */
    override suspend fun eraseAll(obligationId: UUID, at: Instant) {
        db.sql(
            """UPDATE obligation SET reference = 'ELIMINADO-' || id, payer_name = 'Datos eliminados', payer_email = '', concept = 'Datos eliminados', request_hash = '',
                 buyer_id_type = NULL, buyer_id = NULL, buyer_name = NULL, buyer_address = NULL, return_url = NULL, erase_on = NULL, erased_at = :at, updated_at = :at WHERE id = :id""",
        ).bind("at", at.utc()).bind("id", obligationId).fetch().awaitRowsUpdated()
    }

    override suspend fun eraseContact(obligationId: UUID, eraseOn: LocalDate) {
        db.sql("UPDATE obligation SET payer_email = '', erase_on = :on WHERE id = :id").bind("on", eraseOn).bind("id", obligationId).fetch().awaitRowsUpdated()
    }

    override suspend fun due(today: LocalDate, limit: Int): List<UUID> =
        db.sql("SELECT id FROM obligation WHERE erase_on <= :today ORDER BY erase_on LIMIT :limit").bind("today", today).bind("limit", limit).map { r, _ -> r.uuid("id") }.flow().toList()
}
