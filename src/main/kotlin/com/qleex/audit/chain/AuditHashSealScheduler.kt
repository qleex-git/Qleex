package com.qleex.audit.chain

import com.qleex.audit.AuditRepository
import com.qleex.audit.AuditService
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.storage.StorageService
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * W3.6 — ежесуточно публикует «голову» audit hash chain в private S3 bucket.
 *
 * **Что делает**:
 *  - Берёт последнюю запись `audit_events` (по created_at DESC, id DESC).
 *  - Сериализует {date, head_id, head_hash, head_created_at, count_today} в JSON через Jackson.
 *  - Пишет в **app.audit.seal-bucket** как `audit-heads/YYYY-MM-DD.json` (private bucket — отдельный
 *    от media bucket, чтобы forensic anchor не оказался публично enumerable).
 *  - Audit-event `AUDIT_HEAD_SEALED` для аудит-trail.
 *  - На startup ([verifyChainContinuity]): сравнивает live DB head с последним sealed head в S3 →
 *    detect PITR break / chain truncation.
 *
 * **Зачем**: forensic integrity — если кто-то подделает audit_events, hash chain рассыпется,
 * а sealed head в S3 (immutable) даст proof когда и какая запись была последней.
 *
 * **Конфигурация**:
 *  - `app.audit.seal-enabled` — feature flag (default false, включаем после Yandex Object Storage setup).
 *  - `app.audit.seal-bucket` — обязательный non-empty bucket name. Пустой → seal skipped с ERROR.
 *  - `app.audit.seal-key-prefix` — prefix внутри bucket (default `audit-heads`). Validated на startup.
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
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
    @Value("\${app.audit.seal-enabled:false}") private val sealEnabled: Boolean,
    @Value("\${app.audit.seal-bucket:}") private val sealBucket: String,
    @Value("\${app.audit.seal-key-prefix:audit-heads}") private val keyPrefix: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        /** Allowed characters в S3 key prefix — alphanumerics + `_`, `-`, `/`. */
        private val KEY_PREFIX_PATTERN = Regex("[a-zA-Z0-9_/-]+")
    }

    @PostConstruct
    fun validateConfig() {
        if (sealEnabled) {
            require(sealBucket.isNotBlank()) {
                "app.audit.seal-bucket must be set when app.audit.seal-enabled=true " +
                    "(use a private bucket separate from public media bucket)"
            }
        }
        require(keyPrefix.matches(KEY_PREFIX_PATTERN)) {
            "Invalid app.audit.seal-key-prefix: '$keyPrefix' — must match $KEY_PREFIX_PATTERN"
        }
    }

    /**
     * Startup PITR detection: сравнивает последний sealed head в S3 с live DB head.
     * Несовпадение → возможен PITR rollback / chain truncation. Не fail-fast (warning + counter).
     *
     * Использует ApplicationReadyEvent (а не @PostConstruct) чтобы не блокировать context-init
     * сетевыми вызовами и быть корректным при stub-storage в tests.
     */
    @EventListener(ApplicationReadyEvent::class)
    fun verifyChainContinuity() {
        if (!sealEnabled) {
            log.debug("AuditHashSeal continuity-check disabled (seal-enabled=false)")
            return
        }
        if (sealBucket.isBlank()) {
            log.warn("AuditHashSeal continuity-check skipped: seal-bucket not configured")
            return
        }
        try {
            val keys = storageService.listObjectKeys(sealBucket, "$keyPrefix/")
            if (keys.isEmpty()) {
                log.info("AuditHashSeal: no prior seals in s3://{}/{}/ — fresh deployment", sealBucket, keyPrefix)
                return
            }
            val lastKey = keys.maxOrNull() ?: return // ISO date in name → lex-sort = chronological
            val sealedBytes = storageService.downloadObjectFromBucket(sealBucket, lastKey)
            val sealed = objectMapper.readTree(sealedBytes)
            val sealedHash = sealed.get("head_hash")?.asString() ?: run {
                log.warn("AuditHashSeal: sealed seal {} has no head_hash field", lastKey)
                return
            }
            // F10: head must be selected by `seq_num DESC` to match the V26
            // trigger's strict total order. Selecting by `(created_at DESC, id DESC)`
            // can return a different row when sub-microsecond inserts share
            // `created_at`, causing the seal to capture a head that does not
            // match the trigger's view.
            val liveHead = auditRepository.findFirstByOrderBySeqNumDesc()
            val liveHash = liveHead?.currentHash
            // Сравнение: если live > sealed по времени, sealed должен матчить ОДНУ из исторических
            // строк. Минимальная проверка: liveHash должен либо ==sealedHash (no new events since seal)
            // либо быть позже него. Прямое неравенство при liveHead.createdAt < sealed.head_created_at
            // = PITR break (live откатилась раньше sealed снимка).
            val sealedCreatedAt = sealed.get("head_created_at")?.asString()?.let(Instant::parse)
            if (liveHead != null && sealedCreatedAt != null && liveHead.createdAt.isBefore(sealedCreatedAt)) {
                log.error(
                    "AuditHashSeal: PITR break suspected — live head {} ({}) is OLDER than last sealed head {} ({})",
                    liveHash?.take(16), liveHead.createdAt, sealedHash.take(16), sealedCreatedAt,
                )
                meterRegistry.counter("audit.chain.pitr_break_suspected").increment()
            } else {
                log.info(
                    "AuditHashSeal: chain continuity OK (live={}, last sealed={})",
                    liveHash?.take(16), sealedHash.take(16),
                )
            }
        } catch (e: Exception) {
            log.warn("AuditHashSeal continuity-check failed: {}", e.message)
            meterRegistry.counter("audit.chain.continuity_check_failed").increment()
        }
    }

    /** Каждый день в 03:30 UTC (после RetentionScheduler в 03:00). */
    @Scheduled(cron = "\${app.audit.seal-cron:0 30 3 * * *}")
    fun seal() {
        if (!sealEnabled) {
            log.debug("AuditHashSealScheduler disabled (app.audit.seal-enabled=false)")
            return
        }
        if (sealBucket.isBlank()) {
            log.error("AuditHashSeal: seal-enabled=true but seal-bucket is blank — refusing to write")
            meterRegistry.counter("audit.seal.skipped", "reason", "no_bucket_configured").increment()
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

            // F22: idempotent seal-per-day. Without this guard, a same-day re-run
            // (pod restart, duplicate cron trigger, clock skew) would overwrite
            // today's existing seal with a different head_id/head_hash if any
            // events were inserted between the two runs — silently corrupting
            // forensic immutability. HEAD-check is cheap and explicit.
            if (storageService.verifyObjectExistsInBucket(sealBucket, key)) {
                meterRegistry.counter("audit.seal.skipped", "reason", "already_sealed").increment()
                log.info("AuditHashSeal: seal for {} already exists, skipping re-run", dateStr)
                return@execute
            }

            // F10: see commentary above — seal head must use `seq_num DESC`.
            val head = auditRepository.findFirstByOrderBySeqNumDesc()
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

            // Jackson: explicit Map → JSON. Защита от special chars в любом из полей.
            val payloadMap = mapOf(
                "date" to dateStr,
                "head_id" to headId.toString(),
                "head_hash" to headHash,
                "prev_hash" to headPrevHash,
                "head_created_at" to head.createdAt.toString(),
                "count_24h" to countToday,
                "sealed_at" to now.toString(),
                "algorithm" to "sha256",
            )
            val bytes = objectMapper.writeValueAsBytes(payloadMap)

            try {
                storageService.uploadObjectToBucket(sealBucket, key, bytes, "application/json")
            } catch (e: Exception) {
                log.error("AuditHashSeal: upload failed for s3://{}/{}: {}", sealBucket, key, e.message)
                meterRegistry.counter("audit.seal.failed", "reason", "upload").increment()
                throw e
            }

            // Audit trail — сама seal-операция тоже идёт в hash chain.
            val metadataJson = objectMapper.writeValueAsString(
                mapOf(
                    "head_hash" to headHash,
                    "bucket" to sealBucket,
                    "key" to key,
                    "count_24h" to countToday,
                ),
            )
            auditService.log(
                action = "AUDIT_HEAD_SEALED",
                actorId = null,
                entityType = "audit_chain_head",
                entityId = headId.toString(),
                metadata = metadataJson,
            )

            log.info("AuditHashSeal: head={} sealed to s3://{}/{}, count_24h={}", headHash.take(16), sealBucket, key, countToday)
            meterRegistry.counter("audit.seal.success").increment()
        }
    }
}
