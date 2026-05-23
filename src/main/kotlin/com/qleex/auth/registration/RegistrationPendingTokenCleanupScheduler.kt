package com.qleex.auth.registration

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Hourly reaper for `registration_pending_tokens`: hard-deletes rows where
 * `expires_at < now AND consumed_at IS NULL`.
 *
 * Per `feedback_no_gate_retention`: NOT gated behind
 * `app.auth.split-consent.enabled`. Once the flag has been ON and rows
 * exist, they MUST age out even after a flip back to OFF. Lazy purge in
 * [RegistrationPendingTokenService.issue] backstops this scheduler — both
 * layers are needed for resilience against scheduler drift / pod downtime.
 *
 * Cadence: top of every hour at minute 7 (offset from other cleanup
 * schedulers — Postbox webhook dedup runs at minute 5, PendingEmailChange
 * at 04:30 daily). Lock lease 2 minutes — single DELETE on a partial index.
 *
 * Audit row carries `{count, byProvider, oldestAgeHours}` so an operator
 * troubleshooting backlog can see distribution without an extra SQL query.
 * See [RegistrationPendingTokenCleanupService.purgeExpired] for the
 * transactional work.
 */
@Component
class RegistrationPendingTokenCleanupScheduler(
    private val executor: ScheduledJobExecutor,
    private val service: RegistrationPendingTokenCleanupService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(RegistrationPendingTokenCleanupScheduler::class.java)

    @Scheduled(cron = "0 7 * * * *")
    fun run() {
        executor.execute(
            JobConfig(
                name = "registration-pending-cleanup",
                lockLease = Duration.ofMinutes(2),
                jobCategory = JobCategory.RETENTION,
                batchSize = 1000,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val result = service.purgeExpired()
            // Counter even when 0 — operators want non-incrementing rate as a
            // liveness signal (same rationale as PendingEmailChangeCleanupScheduler).
            meterRegistry.counter("auth.registration.pending.expired", "scope", "scheduler")
                .increment(result.deleted.toDouble())
            if (result.deleted > 0) {
                log.info(
                    "RegistrationPendingTokenCleanup: deleted {} expired rows (byProvider={}, oldestAgeHours={})",
                    result.deleted, result.byProvider, result.oldestAgeHours,
                )
            }
        }
    }
}
