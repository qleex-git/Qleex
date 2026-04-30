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
                     -- V26: ORDER BY seq_num matches the trigger's strict-
                     -- total-order key. Pre-V26 events were backfilled with
                     -- seq_num in (created_at ASC, id ASC) order, so the
                     -- chain links are unchanged for legacy rows.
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
        """,
    )
    fun findTamperedEvents(): List<Array<Any?>>
}
