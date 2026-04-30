package com.qleex.retention

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Daily cron at 03:00 UTC iterates every [RetentionPolicy] bean
 * registered in the application context and aggregates deletion
 * counts. Replaces the W3-era god-class `DataRetentionScheduler`.
 *
 * 152-ФЗ rationale (per-policy KDoc has the specific reasoning):
 *   - PII is held only as long as necessary for a documented
 *     business purpose (rate-limit window, forensics, compliance
 *     audit). After cutoff, hard-delete.
 *   - Each domain owns its retention window — auth/otp tunes
 *     `app.auth.retention.otp-days`, payments tunes
 *     `app.payments.retention.webhook-events-days`, etc. Property
 *     prefixes are NOT consolidated because each domain's retention
 *     decision is owned by a different stakeholder (security,
 *     compliance, payments lead).
 *
 * Lock semantics: tx-scoped `data-retention` lock via
 * [ScheduledJobExecutor]. Two pods racing get one runner; the
 * loser sees a `lock_held` skip in the registry.
 *
 * Property migration:
 *   - Cron property kept as `app.payments.retention.cron` for ops
 *     compatibility (no env-var rename needed at deploy).
 *   - Per-policy retention windows stay in their domain prefixes.
 */
@Component
class RetentionScheduler(
    private val policies: List<RetentionPolicy>,
    private val executor: ScheduledJobExecutor,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${app.payments.retention.cron:0 0 3 * * *}")
    fun cleanup() {
        executor.execute(
            JobConfig(
                name = "data-retention",
                lockLease = Duration.ofHours(1),
                jobCategory = JobCategory.RETENTION,
                batchSize = 1000,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val now = Instant.now(clock)
            var totalDeleted = 0
            val deletedByPolicy = LinkedHashMap<String, Int>()

            for (policy in policies) {
                try {
                    val deleted = policy.cleanup(now)
                    deletedByPolicy[policy.name] = deleted
                    totalDeleted += deleted
                    meterRegistry
                        .counter("cleanup.deleted_count", "policy", policy.name)
                        .increment(deleted.toDouble())
                } catch (e: Exception) {
                    // FAIL_FAST at the JobConfig level means the
                    // scheduler aborts on first error; per-item
                    // continue is the wrong semantic here because
                    // policies are independent (no shared tx) and
                    // the on-call would rather see the loud failure.
                    // But: still record what HAS been deleted so the
                    // log gives partial credit.
                    deletedByPolicy[policy.name] = -1
                    meterRegistry
                        .counter("cleanup.failed", "policy", policy.name)
                        .increment()
                    log.error("Retention policy '{}' failed: {}", policy.name, e.message, e)
                    throw e
                }
            }

            if (totalDeleted > 0) {
                log.info("Data retention: total={} {}", totalDeleted, deletedByPolicy)
            }
        }
    }
}
