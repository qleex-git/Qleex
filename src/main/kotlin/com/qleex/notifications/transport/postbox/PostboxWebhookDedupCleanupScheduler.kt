package com.qleex.notifications.transport.postbox

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration

/**
 * Reaps expired dedup rows from `notification_email_webhook_dedup`. Postbox replay window
 * is bounded at 7 days; once `cleanup_after < now` the row can be safely deleted because
 * any further replay of that event would be off-window and Postbox would not retry it.
 *
 * Daily at 05:00 to land outside the 03:00 / 04:00 retention windows used elsewhere
 * (see PushEndpointExpiryScheduler / InboxNotificationExpiryScheduler) — sequential
 * scheduling reduces lock contention on the audit advisory lock.
 *
 * Per `feedback_no_gate_retention`: this scheduler is NOT gated behind
 * `app.email.feature.enabled-categories`. Even if the email feature flag is turned OFF
 * during ops emergency, legacy dedup rows from the previous ON window must still age out.
 * Otherwise the table grows monotonically.
 */
@Component
class PostboxWebhookDedupCleanupScheduler(
    private val executor: ScheduledJobExecutor,
    private val repository: NotificationEmailWebhookDedupRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(PostboxWebhookDedupCleanupScheduler::class.java)

    @Scheduled(cron = "0 0 5 * * *")
    fun run() {
        executor.execute(
            JobConfig(
                name = "postbox-webhook-dedup-cleanup",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 1000,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val deleted = repository.deleteExpired(clock.instant())
            if (deleted > 0) {
                log.info("Postbox webhook dedup cleanup: deleted {} expired rows", deleted)
            }
        }
    }
}
