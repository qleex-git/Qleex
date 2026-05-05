package com.qleex.payments

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

// Retention-only: revokes expired device-trust records (no provider call).
// Runs regardless of `app.payments.enabled`.
@Component
class DeviceTrustExpirationScheduler(
    private val deviceTrustService: DeviceTrustService,
    private val executor: ScheduledJobExecutor,
) {
    @Scheduled(fixedDelay = 300_000) // every 5 min
    fun expireDevices() {
        executor.execute(
            JobConfig(
                name = "device-trust-expiration",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            deviceTrustService.expireDevices()
        }
    }
}
