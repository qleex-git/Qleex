package com.qleex.audit

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.storage.StorageService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * W3.6 — ежесуточно публикует «голову» audit hash chain в S3 cold bucket.
 *
 * **Что делает**:
 *  - Берёт последнюю запись `audit_events` (по created_at DESC, id DESC).
 *  - Сериализует {date, head_id, head_hash, head_created_at, count_today} в JSON.
 *  - Пишет в S3 как `audit-heads/YYYY-MM-DD.json`.
 *  - Audit-event `AUDIT_HEAD_SEALED` для аудит-trail.
 *
 * **Зачем**: forensic integrity — если кто-то подделает audit_events, hash chain рассыпется,
 * а sealed head в S3 (immutable) даст proof когда и какая запись была последней.
 *
 * **Storage**: bucket `qleex-cold-backups`, configured via `app.audit.seal-bucket`.
 * При отсутствии bucket — scheduler логирует WARN и пропускает iteration (не падает).
 *
 * **RFC 3161 timestamp** (опционально): TODO в W3.6+ — добавить вызов freetsa.org
 * чтобы сделать seal NTS-подписанным (currently самой Qleex доверяемся).
 */
@Component
class AuditHashSealScheduler(
    private val auditRepository: AuditRepository,
    private val auditService: AuditService,
    private val storageService: StorageService,
    private val executor: ScheduledJobExecutor,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @Value("\${app.audit.seal-enabled:false}") private val sealEnabled: Boolean,
    @Value("\${app.audit.seal-key-prefix:audit-heads}") private val keyPrefix: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Каждый день в 03:30 UTC (после DataRetentionScheduler в 03:00). */
    @Scheduled(cron = "\${app.audit.seal-cron:0 30 3 * * *}")
    fun seal() {
        if (!sealEnabled) {
            log.debug("AuditHashSealScheduler disabled (app.audit.seal-enabled=false)")
            return
        }
        executor.execute(
            JobConfig(
                name = "audit-hash-seal",
                lockLease = Duration.ofMinutes(10),
                jobCategory = JobCategory.GENERAL,
                batchSize = 1,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val now = Instant.now(clock)
            val date = now.atZone(ZoneOffset.UTC).toLocalDate()
            val dateStr = DateTimeFormatter.ISO_LOCAL_DATE.format(date)
            val key = "$keyPrefix/$dateStr.json"

            val head = auditRepository.findFirstByOrderByCreatedAtDescIdDesc()
            if (head == null) {
                log.warn("AuditHashSeal: no events in audit_events — nothing to seal")
                meterRegistry.counter("audit.seal.skipped", "reason", "empty").increment()
                return@execute
            }

            // Hash columns заполняются BEFORE INSERT trigger'ом (V25). Если null — что-то
            // принципиально сломано (trigger выключен / RLS bypass / migration не применена) —
            // НЕ пишем "null"-литерал в seal, иначе forensic verifier увидит spurious mismatch.
            val headHash = head.currentHash ?: run {
                log.error(
                    "AuditHashSeal: head event {} has null current_hash — V25 trigger may not be active",
                    head.id,
                )
                meterRegistry.counter("audit.seal.skipped", "reason", "null_hash").increment()
                return@execute
            }
            val headPrevHash = head.prevHash ?: run {
                log.error("AuditHashSeal: head event {} has null prev_hash — chain corrupted", head.id)
                meterRegistry.counter("audit.seal.skipped", "reason", "null_prev_hash").increment()
                return@execute
            }
            val headId = head.id ?: run {
                log.error("AuditHashSeal: head event has null id — entity not persisted")
                return@execute
            }

            // delta: записи за последние 24 часа.
            val since = now.minus(Duration.ofDays(1))
            val countToday = auditRepository.countSince(since)

            val payload = buildString {
                append('{')
                append("\"date\":\"").append(dateStr).append("\",")
                append("\"head_id\":\"").append(headId).append("\",")
                append("\"head_hash\":\"").append(headHash).append("\",")
                append("\"prev_hash\":\"").append(headPrevHash).append("\",")
                append("\"head_created_at\":\"").append(head.createdAt).append("\",")
                append("\"count_24h\":").append(countToday).append(",")
                append("\"sealed_at\":\"").append(now).append("\",")
                append("\"algorithm\":\"sha256\"")
                append('}')
            }
            val bytes = payload.toByteArray(Charsets.UTF_8)

            try {
                storageService.uploadObject(key, bytes, "application/json")
            } catch (e: Exception) {
                log.error("AuditHashSeal: upload failed for key={}: {}", key, e.message)
                meterRegistry.counter("audit.seal.failed", "reason", "upload").increment()
                throw e
            }

            // Audit trail — сама seal-операция тоже идёт в hash chain.
            val metadataJson = """{"head_hash":"$headHash","key":"$key","count_24h":$countToday}"""
            auditService.log(
                action = "AUDIT_HEAD_SEALED",
                actorId = null,
                entityType = "audit_chain_head",
                entityId = headId.toString(),
                metadata = metadataJson,
            )

            log.info("AuditHashSeal: head={} sealed to s3://{}, count_24h={}", headHash.take(16), key, countToday)
            meterRegistry.counter("audit.seal.success").increment()
        }
    }
}
