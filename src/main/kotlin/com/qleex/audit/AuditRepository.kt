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
}
