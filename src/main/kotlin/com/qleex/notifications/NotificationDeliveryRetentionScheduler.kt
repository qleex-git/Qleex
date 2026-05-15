package com.qleex.notifications

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * PR-29 §7.7 — daily reaper that scrubs PII from terminal-state
 * notification delivery rows past their retention window. See
 * [NotificationDeliveryRetentionService] for the substantive contract.
 *
 * Schedule: daily 04:15 UTC. Staggered between the existing 04:00 audit
 * verifier and the 04:30 audit-chain health gauge so the three RETENTION-
 * adjacent jobs don't compete for the same DB connections at the same
 * minute.
 *
 * Both branches (SENT scrub + FAILED scrub) run inside a single executor
 * lock so the audit log shows one job execution per day. Exception in the
 * SENT branch does not skip the FAILED branch — wrapped per-branch in
 * runCatching so a transient failure on one status doesn't leave the
 * other status's PII unscrubbed for another 24h.
 */
@Component
class NotificationDeliveryRetentionScheduler(
    private val executor: ScheduledJobExecutor,
    private val service: NotificationDeliveryRetentionService,
) {
    private val log = LoggerFactory.getLogger(NotificationDeliveryRetentionScheduler::class.java)

    @Scheduled(cron = "0 15 4 * * *", zone = "UTC")
    fun run() {
        executor.execute(
            JobConfig(
                name = "notification-delivery-retention",
                lockLease = Duration.ofMinutes(15),
                jobCategory = JobCategory.RETENTION,
                // FAIL_FAST is declarative — the per-branch runCatching
                // below is what actually keeps the second branch running
                // when the first throws.
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            runCatching { service.scrubSentBodies() }
                .onFailure { log.error("[notification-delivery-retention] SENT scrub failed: {}", it.message, it) }
            runCatching { service.scrubFailedBodies() }
                .onFailure { log.error("[notification-delivery-retention] FAILED scrub failed: {}", it.message, it) }
        }
    }
}
