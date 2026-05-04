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
            // F9 (CRIT): bound the result-set size before materializing into the JVM
            // heap. The previous unbounded query loaded every tampered row plus the
            // window-function scratch into work_mem, then iterated the full list to
            // increment counters — at 1M+ tampered rows (e.g. silent change to
            // canonical_audit_payload) this OOMs the pod before any alert fires.
            // The cap also bounds Postgres work_mem usage on the cold path.
            val tampered = auditRepository.findTamperedEvents(verifyMaxRows)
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
}
