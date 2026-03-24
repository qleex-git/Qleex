package com.qleex.notifications

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
class InboxNotificationExpiryScheduler(
    private val executor: ScheduledJobExecutor,
    private val service: InboxNotificationService,
) {
    @Scheduled(cron = "0 0 4 * * *")
    fun run() {
        executor.execute(
            JobConfig(
                name = "inbox-notification-expiry",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 500, // declarative — not enforced by executor
                failureMode = FailureMode.FAIL_FAST, // declarative — not enforced by executor
            ),
        ) {
            service.purgeOldNotifications()
        }
    }
}
