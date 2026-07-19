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

    /**
     * FUZZY name dedup for the preview. Exact equality only catches identical spellings, but the
     * duplicate a master actually creates is «Маша К.» sitting next to «Мария Кузнецова» — same
     * person, different string. pg_trgm finds those.
     *
     * One query for the whole file: the candidate names are passed as a single [separator]-joined
     * string and split back out with `string_to_array`, because a per-row query would be an N+1 over
     * the master's whole base.
     *
     * `%` is the trigram operator, so the GIN index (V74) does the work; the explicit `similarity`
     * filter then applies OUR threshold rather than the session-wide `pg_trgm.similarity_threshold`.
     * Scoped and tombstone-excluded exactly like the other dedup queries.
     *
     * Bounded by [maxRows]: this is a JOIN between the file's names and the master's base, so a big
     * file against a big base is a cross product. The preview only needs the best match per name, and
     * a hint that misses a few rows is far better than a preview that stalls.
     *
     * Returns rows of [queryName, clientId, existingName, similarity].
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT n.q AS query_name, u.id AS client_id, u.name AS existing_name,
                   similarity(LOWER(u.name), n.q) AS sim
            FROM unnest(string_to_array(:names, :separator)) AS n(q)
            JOIN users u
              ON u.merged_into_user_id IS NULL
             AND u.name IS NOT NULL
             AND LOWER(u.name) % n.q
             AND (u.created_by_master_id = :masterId
                  OR EXISTS (SELECT 1 FROM bookings b WHERE b.master_id = :masterId AND b.client_id = u.id))
            WHERE similarity(LOWER(u.name), n.q) >= :threshold
              AND LOWER(u.name) <> n.q
            LIMIT :maxRows
        """,
    )
    fun findSimilarClientNames(
        @Param("masterId") masterId: UUID,
        @Param("names") names: String,
        @Param("separator") separator: String,
        @Param("threshold") threshold: Double,
        @Param("maxRows") maxRows: Int,
    ): List<Array<Any>>
}
