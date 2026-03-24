package com.qleex.notifications.push

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
class PushEndpointExpiryScheduler(
    private val executor: ScheduledJobExecutor,
    private val service: PushEndpointService,
) {
    @Scheduled(cron = "0 0 3 * * *")
    fun run() {
        executor.execute(
            JobConfig(
                name = "push-endpoint-expiry",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200, // declarative — not enforced by executor
                failureMode = FailureMode.FAIL_FAST, // declarative — not enforced by executor
            ),
        ) {
            service.pruneStaleEndpoints()
        }
    }
}
