package com.qleex.packages

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

// Retention-only: marks expired ClientPackages in DB (no provider call).
// Runs regardless of `app.payments.enabled` so packages purchased during a
// previous flag-ON window still expire on their `expiresAt` date.
@Component
class PackageExpiryScheduler(
    private val packageService: PackageService,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 4 * * *")
    fun expirePackages() {
        executor.execute(
            JobConfig(
                name = "package-expiry",
                lockLease = Duration.ofMinutes(10),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            val count = packageService.expirePackages()
            if (count > 0) log.info("package_expiry: expired {} packages", count)
        }
    }
}
