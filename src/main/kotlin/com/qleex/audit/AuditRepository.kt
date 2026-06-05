package com.qleex.audit

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

// NB: findChainAfter был удалён в W3 audit-fix — verify-batch-size config был dead.
// Если потребуется chunked verifier для >10M rows — см. AuditHashVerifier TODO.

interface AuditRepository : JpaRepository<AuditEvent, UUID> {

    fun findByActorIdOrderByCreatedAtDesc(actorId: UUID, pageable: Pageable): Page<AuditEvent>

    /** Count of audit rows for a single action — Phase B2 follow-up: tighter than findAll().count{}. */
    fun countByAction(action: String): Long

    /** Most recent audit row for an entity matching any of [actions] — e.g. who last granted a role
     *  (Phase 3b access-review "granted-by"). */
    fun findFirstByEntityIdAndActionInOrderByCreatedAtDesc(entityId: String, actions: Collection<String>): AuditEvent?

    /** Count of an action since [since] — quarterly-reminder idempotency (Phase 3b). */
    fun countByActionAndCreatedAtAfter(action: String, since: Instant): Long

    /**
     * Голова hash chain (W3.5/W3.6): последняя зафиксированная запись по (created_at DESC, id DESC).
     * Использует Spring Data method naming для совместимости с любым JPA provider'ом
     * (JPQL `LIMIT` — Hibernate-extension, не стандарт).
     */
    fun findFirstByOrderByCreatedAtDescIdDesc(): AuditEvent?

    /**
     * F10/F20: canonical chain head — same total-order key as the V26 trigger
     * (`seq_num DESC`). Use this in preference to
     * [findFirstByOrderByCreatedAtDescIdDesc] anywhere the seal/verifier
     * needs to read the row that the trigger considers "latest". At
     * sub-microsecond insert rates two rows can share `created_at` while
     * differing in `seq_num`; the older method silently returns the wrong
     * branch and produces spurious tamper alerts on the next continuity
     * check.
     */
    fun findFirstByOrderBySeqNumDesc(): AuditEvent?

    /** Считает все события за период — мера delta между двумя seal'ами. */
    @Query("SELECT COUNT(a) FROM AuditEvent a WHERE a.createdAt > :since")
    fun countSince(@Param("since") since: Instant): Long

    /**
     * Native query: пересчитывает hash chain в БД через ту же `canonical_audit_payload()`
     * функцию что использует trigger (V25), и возвращает все строки где stored
     * `current_hash` или `prev_hash` НЕ совпадают с computed.
     *
     * **Bit-exact match с trigger гарантирован** — обе стороны используют одну и ту же
     * SQL-функцию, поэтому formatting timestamp/JSONB/UUID идентично.
     *
     * **Производительность**: window function над всей таблицей. Для <1M строк OK.
     * Для 10M+ нужен chunked-режим: см. TODO в AuditHashVerifier.
     *
     * **V26 ordering**: `ORDER BY seq_num ASC` matches the trigger's strict
     * total-order key. Pre-V26 events were backfilled with seq_num in
     * (created_at ASC, id ASC) order so chain links are unchanged for legacy rows.
     *
     * **No SQL `--` line comments inside the query body** — Spring Data JPA's
     * native-query bootstrapping parser (Hibernate 7 / Spring Boot 4) chokes
     * on them at startup with `IllegalArgumentException` while resolving the
     * method's projection.
     *
     * Возвращает row-tuple `(id, expected_current_hash, stored_current_hash, expected_prev_hash, stored_prev_hash)`.
     * Пустой результат = chain integrity OK.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH ordered AS (
              SELECT id, created_at, actor_id, action, metadata,
                     prev_hash AS stored_prev_hash,
                     current_hash AS stored_current_hash,
                     LAG(current_hash) OVER (ORDER BY seq_num ASC) AS expected_prev_hash
                FROM audit_events
            ),
            recomputed AS (
              SELECT id,
                     stored_prev_hash,
                     stored_current_hash,
                     COALESCE(expected_prev_hash, repeat('0', 64)) AS expected_prev_hash,
                     encode(
                       digest(
                         canonical_audit_payload(
                           id, created_at, actor_id, action, metadata,
                           COALESCE(expected_prev_hash, repeat('0', 64))
                         ),
                         'sha256'
                       ),
                       'hex'
                     ) AS expected_current_hash
                FROM ordered
            )
            SELECT id::text, expected_current_hash, stored_current_hash,
                   expected_prev_hash, stored_prev_hash
              FROM recomputed
             WHERE stored_current_hash IS DISTINCT FROM expected_current_hash
                OR stored_prev_hash    IS DISTINCT FROM expected_prev_hash
             LIMIT :limit
        """,
    )
    fun findTamperedEvents(@org.springframework.data.repository.query.Param("limit") limit: Int): List<Array<Any?>>

    /**
     * M17 — chunked variant of [findTamperedEvents]. Verifies the hash chain
     * for a `seq_num` window [`fromSeq`, `toSeq`]. The caller threads the
     * previous chunk's terminal `current_hash` as `anchorPrevHash`, so the
     * LAG window inside this chunk correctly reconstructs the inter-chunk
     * boundary.
     *
     * For the very first chunk (lowest seq_num in the table), pass
     * `anchorPrevHash = repeat('0', 64)` — matches the trigger's seed for
     * the genesis row.
     *
     * Returns the same row-tuple shape as [findTamperedEvents] plus the
     * `current_hash` of the chunk's last row as the 6th column — the caller
     * uses it as the next chunk's `anchorPrevHash`.
     *
     * Note: when the chunk window is empty (no rows in [fromSeq, toSeq]),
     * the result is empty and the caller must fall back to `anchorPrevHash`
     * (i.e. the chain didn't move).
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH ordered AS (
              SELECT id, seq_num, created_at, actor_id, action, metadata,
                     prev_hash AS stored_prev_hash,
                     current_hash AS stored_current_hash,
                     CASE WHEN seq_num = (SELECT MIN(seq_num) FROM audit_events WHERE seq_num >= :fromSeq AND seq_num <= :toSeq)
                          THEN :anchorPrevHash
                          ELSE LAG(current_hash) OVER (ORDER BY seq_num ASC)
                     END AS expected_prev_hash
                FROM audit_events
               WHERE seq_num >= :fromSeq AND seq_num <= :toSeq
            ),
            recomputed AS (
              SELECT id, seq_num, stored_current_hash, stored_prev_hash,
                     COALESCE(expected_prev_hash, repeat('0', 64)) AS expected_prev_hash,
                     encode(
                       digest(
                         canonical_audit_payload(
                           id, created_at, actor_id, action, metadata,
                           COALESCE(expected_prev_hash, repeat('0', 64))
                         ),
                         'sha256'
                       ),
                       'hex'
                     ) AS expected_current_hash
                FROM ordered
            )
            SELECT id::text, expected_current_hash, stored_current_hash,
                   expected_prev_hash, stored_prev_hash, seq_num
              FROM recomputed
             ORDER BY seq_num ASC
             LIMIT :limit
        """,
    )
    fun findTamperedEventsInWindow(
        @org.springframework.data.repository.query.Param("fromSeq") fromSeq: Long,
        @org.springframework.data.repository.query.Param("toSeq") toSeq: Long,
        @org.springframework.data.repository.query.Param("anchorPrevHash") anchorPrevHash: String,
        @org.springframework.data.repository.query.Param("limit") limit: Int,
    ): List<Array<Any?>>

    /**
     * M17 — fetch the `current_hash` for a single seq_num. Used by the
     * chunked verifier to seed the next chunk's anchor when the previous
     * chunk's terminal row WAS tampered (in which case the stored hash is
     * not trustworthy — use the recomputed expected value instead).
     */
    @Query(
        nativeQuery = true,
        value = "SELECT current_hash FROM audit_events WHERE seq_num = :seqNum",
    )
    fun findCurrentHashBySeqNum(@org.springframework.data.repository.query.Param("seqNum") seqNum: Long): String?

    /**
     * M17 — seq_num bounds for chunked iteration. Returns `[min, max]` of
     * `audit_events.seq_num`; caller walks chunks of size N between them.
     */
    @Query(
        nativeQuery = true,
        value = "SELECT MIN(seq_num) AS min_seq, MAX(seq_num) AS max_seq FROM audit_events",
    )
    fun findSeqNumBounds(): Array<Any?>
}
