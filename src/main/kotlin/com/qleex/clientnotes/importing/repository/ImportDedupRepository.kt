package com.qleex.clientnotes.importing.repository

import com.qleex.users.entity.User
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.util.UUID

/**
 * Read-only dedup support for client import: given a set of normalized +7… phones, return those that
 * already belong to THIS master's clients (via a PHONE identity OR — for symmetry with the shipped
 * client search — a stub_phone_e164), so the import preview can propose LINK_EXISTING instead of
 * creating a duplicate. Scoped to the master: a global registered user the master has never served is
 * NOT returned. Tombstoned (merged-away) users are excluded.
 */
interface ImportDedupRepository : Repository<User, UUID> {
    @Query(
        nativeQuery = true,
        value = """
            SELECT uai.provider_user_id AS phone, u.id AS client_id
            FROM users u
            JOIN user_auth_identities uai ON uai.user_id = u.id AND uai.provider = 'PHONE'
            WHERE uai.provider_user_id IN (:phones)
              AND u.merged_into_user_id IS NULL
              AND (u.created_by_master_id = :masterId
                   OR EXISTS (SELECT 1 FROM bookings b WHERE b.master_id = :masterId AND b.client_id = u.id))
            UNION
            SELECT u.stub_phone_e164 AS phone, u.id AS client_id
            FROM users u
            WHERE u.stub_phone_e164 IN (:phones)
              AND u.merged_into_user_id IS NULL
              AND u.created_by_master_id = :masterId
        """,
    )
    fun findExistingClientPhones(
        @Param("masterId") masterId: UUID,
        @Param("phones") phones: Collection<String>,
    ): List<Array<Any>>

    /**
     * Name dedup: of the given lower-cased names, return those that already match (case-insensitive
     * exact) one of THIS master's live clients — so the preview can warn "possible duplicate" on a
     * CREATE row. Soft signal only (we never auto-link on a name). Scoped + tombstone-excluded like
     * the phone dedup. (Typo-tolerant trgm fuzziness is a future refinement — batch-binding a text[]
     * for pg_trgm `%` is non-trivial via JPA, and case/space-normalized exact covers the common case.)
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT DISTINCT lower(u.name)
            FROM users u
            WHERE u.name IS NOT NULL AND lower(u.name) IN (:lowerNames)
              AND u.merged_into_user_id IS NULL
              AND (u.created_by_master_id = :masterId
                   OR EXISTS (SELECT 1 FROM bookings b WHERE b.master_id = :masterId AND b.client_id = u.id))
        """,
    )
    fun findExistingClientNames(
        @Param("masterId") masterId: UUID,
        @Param("lowerNames") lowerNames: Collection<String>,
    ): List<String>

    /**
     * Global account dedup: of the given phones, return those already belonging to ANY non-tombstoned
     * Qleex user via a PHONE identity — regardless of master. The import COMMIT will NOT adopt such a user
     * to this master (privacy: it never auto-links a master to an account they've never served), so the
     * PREVIEW classifies these as SKIP rather than CREATE, keeping the preview counts honest vs the
     * committed outcome. Differs from [findExistingClientPhones], which is scoped to THIS master's own
     * clients (→ LINK_EXISTING).
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT DISTINCT uai.provider_user_id
            FROM user_auth_identities uai
            JOIN users u ON u.id = uai.user_id
            WHERE uai.provider = 'PHONE'
              AND uai.provider_user_id IN (:phones)
              AND u.merged_into_user_id IS NULL
        """,
    )
    fun findRegisteredPhones(@Param("phones") phones: Collection<String>): List<String>
}
