package com.qleex.audit.chain

import com.qleex.audit.AuditRepository
import com.qleex.audit.AuditService
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant

/**
 * W3.6 — еженедельно пересчитывает audit hash chain и сверяет с записанными значениями.
 *
 * **Делегирует pg-расчёт SQL-запросу** (`AuditRepository.findTamperedEvents`) — bit-exact match
 * с trigger'ом гарантирован: обе стороны используют одну и ту же SQL-функцию
 * `canonical_audit_payload()` (определена в V25__audit_hash_chain.sql).
 *
 * **Когда mismatch может случиться легитимно**: только если кто-то залез в БД напрямую и
 * UPDATE/DELETE. RLS в V25 это блокирует на уровне PG, но verifier — последняя линия защиты
 * (PostgreSQL superuser bypass'ит RLS — см. ops checklist).
 *
 * **Действия при tamper**:
 *  - ERROR в логах с tampered IDs (без раскрытия full hash в shared log pipeline).
 *  - Counter `audit.chain.tampered{reason}` инкрементируется.
 *  - Audit event `AUDIT_CHAIN_TAMPERED` (сама запись попадёт в hash chain — следующий verifier'у).
 *  - **TODO**: alert в Telegram через AlertEvaluationScheduler (W5).
 *
 * **Производительность / scaling**: текущая реализация — single SELECT через window function
 * над всей таблицей. Для <1M строк (год Qleex MVP) это OK (~5-10 сек). При росте до 10M+
 * требуется chunked-режим: пересчёт incremental с last sealed head через `findChainAfter`
 * (deferred — см. infra-plan I40 enhancement).
 */
@Component
class AuditHashVerifier(
    private val auditRepository: AuditRepository,
    private val auditService: AuditService,
    private val executor: ScheduledJobExecutor,
    private val meterRegistry: MeterRegistry,
    private val objectMapper: ObjectMapper,
    @Value("\${app.audit.verify-enabled:false}") private val verifyEnabled: Boolean,
    @Value("\${app.audit.verify-max-rows:10000}") private val verifyMaxRows: Int,
    // M17 — When audit_events has more than this many rows, switch from the
    // single-shot window-function path to chunked iteration. Default 1M is
    // conservative (10× our 100k baseline) — beyond it, the cold-path
    // work_mem usage on a 256MB pod becomes the limiting factor.
    @Value("\${app.audit.verify-chunked-threshold:1000000}") private val chunkedThreshold: Long,
    // Chunk size for the seq_num window. 100k rows × ~250B per row ≈ 25MB,
    // well under work_mem on prod sizing.
    @Value("\${app.audit.verify-chunk-size:100000}") private val chunkSize: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Limit для sample tampered IDs в audit_event metadata (не загромождать payload). */
        private const val MAX_SAMPLE_IDS = 20
    }

    /** Каждое воскресенье в 04:00 UTC. */
    @Scheduled(cron = "\${app.audit.verify-cron:0 0 4 * * SUN}")
    fun verify() {
        if (!verifyEnabled) {
            log.debug("AuditHashVerifier disabled (app.audit.verify-enabled=false)")
            return
        }
        executor.execute(
            JobConfig(
                name = "audit-hash-verify",
                lockLease = Duration.ofHours(2),
                jobCategory = JobCategory.GENERAL,
                batchSize = 1,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val started = Instant.now()
            // M17 — table-size-aware verification strategy:
            //   - small tables (<chunkedThreshold rows) use the single-shot
            //     window-function path (verifyMaxRows-capped, F9).
            //   - large tables use chunked seq_num iteration so neither PG
            //     work_mem nor JVM heap balloons at scale.
            val rowCount = auditRepository.count()
            val tampered = if (rowCount < chunkedThreshold) {
                auditRepository.findTamperedEvents(verifyMaxRows)
            } else {
                verifyChunked(rowCount)
            }
            val truncated = tampered.size >= verifyMaxRows
            val duration = Duration.between(started, Instant.now())

            if (tampered.isNotEmpty()) {
                if (truncated) {
                    meterRegistry.counter("audit.chain.tampered.truncated").increment()
                    log.error(
                        "AuditHashVerifier: tamper sample truncated at limit={}; full extent unknown — investigate",
                        verifyMaxRows,
                    )
                }
                val ids = tampered.take(MAX_SAMPLE_IDS).joinToString(",") { (it[0] as? String).orEmpty() }
                tampered.forEach { row ->
                    // Bind ALL columns в named locals — защита от mislabel при column reorder в SQL.
                    val id = row[0] as? String
                    val expectedCurr = row[1] as? String
                    val storedCurr = row[2] as? String
                    val expectedPrev = row[3] as? String
                    val storedPrev = row[4] as? String
                    val reason = when {
                        storedCurr != expectedCurr -> "current_hash_mismatch"
                        else -> "prev_hash_mismatch"
                    }
                    // Логируем только id и reason на ERROR — full hashes идут в DEBUG для forensics.
                    // Это сужает information exposure через shared log pipeline (Sentry/Loki).
                    log.error("AuditHashVerifier: TAMPERED id={}, reason={}", id, reason)
                    log.debug(
                        "AuditHashVerifier: tamper detail id={}, stored.curr={}, expected.curr={}, " +
                            "stored.prev={}, expected.prev={}",
                        id, storedCurr, expectedCurr, storedPrev, expectedPrev,
                    )
                    meterRegistry.counter("audit.chain.tampered", "reason", reason).increment()
                }
                // Use ObjectMapper to match the seal scheduler's W3 audit-fix
                // pattern: special chars in any field would otherwise corrupt
                // the canonical JSON the audit hash chain trigger consumes.
                // UUIDs in `ids` are safe today, but defensive consistency
                // matters more than the savings of inline string concat.
                val metadataJson = objectMapper.writeValueAsString(
                    mapOf(
                        "tampered_count" to tampered.size,
                        "truncated" to truncated,
                        "sample_ids" to ids,
                        "duration_ms" to duration.toMillis(),
                    ),
                )
                auditService.log(
                    action = "AUDIT_CHAIN_TAMPERED",
                    metadata = metadataJson,
                )
                log.error(
                    "AuditHashVerifier: completed with {} tampered events (duration={}); sample_ids={}",
                    tampered.size, duration, ids,
                )
            } else {
                meterRegistry.counter("audit.chain.verified.clean").increment()
                log.info("AuditHashVerifier: completed clean (duration={})", duration)
            }
            meterRegistry.timer("audit.chain.verify.duration").record(duration)
        }
    }

    /**
     * M17 — chunked verification. Walk audit_events in fixed-size seq_num
     * windows, threading the previous chunk's terminal `current_hash` as
     * the next chunk's anchor (so the in-chunk LAG window joins seamlessly
     * with the global chain).
     *
     * Genesis case: first chunk uses repeat('0', 64) as anchor (matches the
     * trigger seed for the lowest-seq_num row in V25).
     *
     * Tampering propagation: if a chunk's terminal row was itself tampered,
     * its `stored_current_hash` is untrustworthy as the next chunk's anchor.
     * We use the recomputed `expected_current_hash` from the tampered tuple
     * instead — that way the next chunk doesn't cascade-flag every row as
     * tampered just because of a single earlier breakage.
     *
     * Total runtime is O(rows), but PG work_mem stays bounded at
     * chunk_size × per-row overhead. The verifier accumulates up to
     * verifyMaxRows tampered tuples then short-circuits.
     */
    private fun verifyChunked(rowCount: Long): List<Array<Any?>> {
        val bounds = auditRepository.findSeqNumBounds()
        val minSeqNullable = (bounds[0] as? Number)?.toLong()
        val maxSeqNullable = (bounds[1] as? Number)?.toLong()
        if (minSeqNullable == null || maxSeqNullable == null) return emptyList()
        val minSeq: Long = minSeqNullable
        val maxSeq: Long = maxSeqNullable

        log.info(
            "AuditHashVerifier: chunked path engaged for rowCount={} (threshold={}); chunkSize={}, range=[{}, {}]",
            rowCount, chunkedThreshold, chunkSize, minSeq, maxSeq,
        )
        val accumulated = ArrayList<Array<Any?>>(verifyMaxRows)
        var anchor = "0".repeat(64)
        var from: Long = minSeq
        while (from <= maxSeq && accumulated.size < verifyMaxRows) {
            val to: Long = (from + chunkSize - 1).coerceAtMost(maxSeq)
            val chunk = auditRepository.findTamperedEventsInWindow(
                from, to, anchor, verifyMaxRows - accumulated.size,
            )
            // For non-tampered chunks, the underlying SQL returns no rows.
            // Pull the chunk's terminal stored current_hash from the DB
            // directly so the next chunk's anchor is correct.
            if (chunk.isEmpty()) {
                anchor = auditRepository.findCurrentHashBySeqNum(to) ?: anchor
            } else {
                accumulated.addAll(chunk)
                // The last tampered row's expected_current_hash is the
                // truthful chain head past this chunk; use it (not the
                // tampered stored value) for the next chunk's anchor.
                val lastRow = chunk.last()
                anchor = (lastRow[1] as? String) ?: anchor
            }
            from = to + 1
        }
        meterRegistry.counter("audit.chain.verify.chunked_runs").increment()
        return accumulated
    }
}
