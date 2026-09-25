package com.qleex.notifications.email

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

/**
 * Daily reaper for `pending_email_changes` per `docs/plans/email-system.md` §1.6.
 *
 * Marks rows whose 24h revert window has passed (`revert_expires_at < now`) as
 * `finalized_at = now`. Without this scheduler:
 *  - The unique-partial indexes `uq_pending_email_changes_token_active` and
 *    `uq_pending_email_changes_new_email_active` keep treating expired-but-
 *    unfinalised rows as "active". A user who initiated a change but never
 *    consumed the revert link would block ALL future changes targeting the
 *    same `new_email` (across any user) for the lifetime of the row.
 *  - The table grows monotonically — every confirmed change leaves a row
 *    that never reaches a terminal state on its own.
 *
 * V49 ships the dedicated `idx_pending_email_changes_reaper` partial index
 * (active rows only) so this query is fast even with millions of historical
 * rows.
 *
 * Cadence: 04:30 daily — 30 min after the Postbox webhook dedup cleanup
 * (05:00) is the wrong order; we want the email reaper BEFORE morning
 * traffic ramps so the ITT (incident response time) on a stuck change is
 * minimised. Lock lease 5 min — single UPDATE statement on a partial index
 * touches at most ~thousands of rows per day under realistic volume.
 *
 * Per `feedback_no_gate_retention`: NOT gated behind
 * `app.email.management.enabled`. Once management has been ON and rows
 * exist, they MUST age out even after a flag-flip back to OFF. A reaper
 * that respects the flag would zombie legacy rows from the previous ON
 * window indefinitely.
 */
@Component
class PendingEmailChangeCleanupScheduler(
    private val executor: ScheduledJobExecutor,
    private val repository: PendingEmailChangeRepository,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(PendingEmailChangeCleanupScheduler::class.java)

    @Scheduled(cron = "0 30 4 * * *")
    fun run() {
        executor.execute(
            JobConfig(
                name = "pending-email-change-cleanup",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 1000,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val finalized = repository.finalizeExpired(clock.instant())
            // Liveness and volume are separate counters: increment(0.0) does not move
            // a counter, so a single "finalized" counter looked exactly like a dead
            // scheduler on every quiet day. `runs` (+1 per run) is what a
            // "scheduler stopped" alert must watch; `finalized` is volume only.
            meterRegistry.counter("email.management.pending_change.cleanup.runs").increment()
            meterRegistry.counter("email.management.pending_change.finalized").increment(finalized.toDouble())
            if (finalized > 0) {
                log.info("PendingEmailChangeCleanup: finalized {} expired rows", finalized)
            }
        }
    }
}
