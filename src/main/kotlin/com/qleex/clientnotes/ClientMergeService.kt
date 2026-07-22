package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.ContactKind
import com.qleex.users.repository.UserRepository
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * T1.1 — merge a master's STUB client into one of their existing clients (the survivor): repoint
 * every `client_id` row stub→survivor, resolving the four UNIQUE collisions first, then tombstone
 * the stub via `merged_into_user_id`. One transaction; idempotent (re-merging into the same survivor
 * is a no-op). Destructive → never automatic: only reached via the explicit merge endpoint after the
 * master confirms (the promotion bridge surfaces the conflict that prompts it).
 *
 * Collision policy (the survivor's row wins; the stub's duplicate is removed):
 *  - client_tag_assignments / waitlist_entries / recurring_bookings(active) → dedupe (delete stub dup)
 *  - client_notes → text-merge the stub's note into the survivor's (capped at the 2000-char CHECK)
 */
@Service
class ClientMergeService(
    private val userRepository: UserRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
) {
    @PersistenceContext
    private lateinit var em: EntityManager

    companion object {
        // Every table with a client_id FK → users(id), repointed stub→survivor on merge. Verified
        // exhaustive against the live schema by ClientMergeIntegrationTest (information_schema guard).
        // imported_visit (V46) carries client_id with ON DELETE CASCADE and has NO UNIQUE on
        // (master_id, client_id) → plain repoint, no collision step. Omitting it would orphan a
        // master's manually-recorded past visits under the tombstoned stub (and risk a cascade-delete
        // of that history if the stub row is ever removed).
        // retail_sales (V60 table, V66 added the client_id FK → users ON DELETE SET NULL) likewise has
        // NO UNIQUE on (master_id, client_id) → plain repoint. Omitting it would leave a master's
        // over-the-counter sales attributed to the tombstoned stub (and nulled if the stub is deleted),
        // desyncing them from the client's realized-income history.
        internal val CLIENT_ID_TABLES = listOf(
            "booking_intents", "bookings", "booking_chat_threads", "client_notes", "client_packages",
            "client_tag_assignments", "imported_visit", "recurring_bookings", "retail_sales",
            "retention_reminders", "reviews", "visit_photos", "waitlist_entries",
        )
    }

    @Transactional
    fun merge(masterUser: User, stubId: UUID, survivorId: UUID): User {
        if (stubId == survivorId) throw BusinessRuleException("Нельзя объединить клиента с самим собой")
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id) { "master not persisted" })
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id)

        // Pessimistic-lock the stub: two concurrent merges of the same stub serialise, so the loser
        // hits the already-merged idempotency guard below instead of double-repointing.
        val stub = userRepository.findByIdForUpdate(stubId) ?: throw NotFoundException("Клиент не найден")
        // Lock the survivor too: two concurrent merges into the SAME survivor would otherwise both
        // read its client_notes in snapshot and the collision text-merge of the second would clobber
        // the first. Stub is always locked first (above) so the lock order is stub→survivor.
        val survivor = userRepository.findByIdForUpdate(survivorId) ?: throw NotFoundException("Целевой клиент не найден")

        // Source MUST be this master's own STUB (404 — don't leak foreign ids).
        if (stub.contactKind != ContactKind.STUB || stub.createdByMasterId != masterId) {
            throw NotFoundException("Клиент не найден")
        }
        // Idempotency: already merged.
        stub.mergedIntoUserId?.let { existing ->
            if (existing == survivorId) return survivor
            throw BusinessRuleException("Этот клиент уже объединён с другим")
        }
        // Survivor must be a LIVE client, never a tombstone — else data is repointed into a dead end
        // that can't authenticate. A merged stub keeps contactKind=STUB + createdByMasterId, so the
        // ownership check below would pass; reject the tombstone explicitly first.
        if (survivor.mergedIntoUserId != null) {
            throw BusinessRuleException("Целевой клиент уже объединён — выберите актуального клиента")
        }
        // Survivor must also be this master's client (a booking with them, or another of their stubs)
        // — never merge into an arbitrary platform user.
        val survivorIsClient = bookingRepository.existsByMasterIdAndClientId(masterId, survivorId) ||
            survivor.createdByMasterId == masterId
        if (!survivorIsClient) throw NotFoundException("Целевой клиент не найден")

        val repointed = repointAndTombstone(stub, survivor)

        auditService.log(
            "CLIENT_MERGED", masterUser.id, "USER", stubId.toString(),
            objectMapper.writeValueAsString(
                mapOf("survivorId" to survivorId.toString(), "masterId" to masterId.toString(), "rowsRepointed" to repointed.toString()),
            ),
        )
        return survivor
    }

    /**
     * The destructive core of a merge, shared by the master-initiated [merge] and the client-initiated
     * registration claim ([StubClaimService.claimByPhone]): resolve the UNIQUE collisions (survivor wins),
     * repoint every `client_id` row stub→survivor across [CLIENT_ID_TABLES], then tombstone the stub.
     * Returns the number of rows repointed (audit metadata).
     *
     * ⚠️ Authorization-free and audit-free by design — the CALLER MUST have (1) verified it is allowed to
     * fold [stub] into [survivor], (2) pessimistically locked [stub] (so concurrent merges/claims of the
     * same stub serialise on the already-merged guard), and (3) be inside an active transaction (the
     * native UPDATE/DELETEs would otherwise auto-commit individually). Re-merging an already-tombstoned
     * stub is the caller's responsibility to skip; this method does not re-check `mergedIntoUserId`.
     */
    fun repointAndTombstone(stub: User, survivor: User): Int {
        val stubId = requireNotNull(stub.id) { "stub not persisted" }
        val survivorId = requireNotNull(survivor.id) { "survivor not persisted" }
        if (stubId == survivorId) return 0

        // ── Resolve UNIQUE collisions before repointing (the stub's duplicate loses) ──
        exec(
            "DELETE FROM client_tag_assignments WHERE client_id = :stub " +
                "AND (master_id, tag_id) IN (SELECT master_id, tag_id FROM client_tag_assignments WHERE client_id = :survivor)",
            stubId, survivorId,
        )
        exec(
            // V44 made the waitlist unique PARTIAL (status IN ACTIVE/OFFERED) — only those collide;
            // terminal-status rows (CANCELLED/EXPIRED/BOOKED) are repointed by the loop, not deleted.
            "DELETE FROM waitlist_entries WHERE client_id = :stub AND status IN ('ACTIVE', 'OFFERED') " +
                "AND (master_id, service_id, desired_date) IN " +
                "(SELECT master_id, service_id, desired_date FROM waitlist_entries WHERE client_id = :survivor AND status IN ('ACTIVE', 'OFFERED'))",
            stubId, survivorId,
        )
        exec(
            "DELETE FROM recurring_bookings WHERE client_id = :stub AND status = 'ACTIVE' " +
                "AND (master_id, service_id, day_of_week, preferred_time) IN " +
                "(SELECT master_id, service_id, day_of_week, preferred_time FROM recurring_bookings WHERE client_id = :survivor AND status = 'ACTIVE')",
            stubId, survivorId,
        )
        // client_notes (master_id, client_id): text-merge the stub note into the survivor's (≤2000 CHECK),
        // then drop the stub's colliding note so the remaining repoint can't violate the UNIQUE.
        exec(
            "UPDATE client_notes r SET note = LEFT(r.note || E'\\n— объединено —\\n' || s.note, 2000), updated_at = now() " +
                "FROM client_notes s WHERE r.client_id = :survivor AND s.client_id = :stub AND r.master_id = s.master_id",
            stubId, survivorId,
        )
        exec(
            "DELETE FROM client_notes WHERE client_id = :stub AND master_id IN (SELECT master_id FROM client_notes WHERE client_id = :survivor)",
            stubId, survivorId,
        )
        // booking_chat_threads relationship threads (V37): UNIQUE (master_user_id, client_id) WHERE
        // booking_id IS NULL. Drop the stub's relationship thread when the survivor already has one
        // with the same master; booking-scoped threads (booking_id set) have no such unique → repointed.
        exec(
            "DELETE FROM booking_chat_threads WHERE client_id = :stub AND booking_id IS NULL " +
                "AND master_user_id IN (SELECT master_user_id FROM booking_chat_threads WHERE client_id = :survivor AND booking_id IS NULL)",
            stubId, survivorId,
        )

        // ── Repoint every remaining client_id row stub→survivor ──
        var repointed = 0
        for (table in CLIENT_ID_TABLES) {
            repointed += em.createNativeQuery("UPDATE $table SET client_id = :survivor WHERE client_id = :stub")
                .setParameter("survivor", survivorId)
                .setParameter("stub", stubId)
                .executeUpdate()
        }

        stub.mergedIntoUserId = survivorId
        userRepository.save(stub)
        return repointed
    }

    private fun exec(sql: String, stub: UUID, survivor: UUID) {
        em.createNativeQuery(sql).setParameter("stub", stub).setParameter("survivor", survivor).executeUpdate()
    }
}
