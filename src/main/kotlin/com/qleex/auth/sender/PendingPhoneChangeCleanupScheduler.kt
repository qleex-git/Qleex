package com.qleex.auth.sender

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
 * Daily reaper for `pending_phone_changes` (Stage 3 of plan
 * snazzy-swinging-river.md). Mirror of [com.qleex.notifications.email.PendingEmailChangeCleanupScheduler].
 *
 * Marks rows whose 24h revert window has passed (`revert_expires_at < now`) as
 * `finalized_at = now`. Without this scheduler:
 *  - The unique-partial indexes `uq_pending_phone_changes_token_active` and
 *    `uq_pending_phone_changes_new_phone_active` keep treating expired-but-
 *    unfinalised rows as "active". A user who initiated a change but never
 *    consumed the revert link would block ALL future changes targeting the
 *    same `new_phone` (across any user) for the lifetime of the row.
 *  - The table grows monotonically — every confirmed change leaves a row
 *    that never reaches a terminal state on its own.
 *
 * V69 ships the dedicated `idx_pending_phone_changes_reaper` partial index
 * (active rows only) so this query is fast even with millions of historical
 * rows.
 *
 * Cadence: 04:45 daily — offset 15 min from the email cleanup (04:30) so the
 * two reapers don't contend on the same DB CPU window. Lock lease 5 min —
 * single UPDATE statement on a partial index, touches at most thousands of
 * rows per day under realistic volume.
 *
 * Per `feedback_no_gate_retention`: NOT gated behind
 * `app.phone.management.enabled`. Once management has been ON and rows
 * exist, they MUST age out even after a flag-flip back to OFF. A reaper
 * that respects the flag would zombie legacy rows from the previous ON
 * window indefinitely.
 */
@Component
class PendingPhoneChangeCleanupScheduler(
    private val executor: ScheduledJobExecutor,
    private val repository: PendingPhoneChangeRepository,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(PendingPhoneChangeCleanupScheduler::class.java)

    @Scheduled(cron = "0 45 4 * * *")
    fun run() {
        executor.execute(
            JobConfig(
                name = "pending-phone-change-cleanup",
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
            meterRegistry.counter("phone.management.pending_change.cleanup.runs").increment()
            meterRegistry.counter("phone.management.pending_change.finalized").increment(finalized.toDouble())
            if (finalized > 0) {
                log.info("PendingPhoneChangeCleanup: finalized {} expired rows", finalized)
            }
        }
    }
}
