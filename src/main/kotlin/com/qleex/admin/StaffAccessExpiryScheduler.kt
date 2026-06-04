package com.qleex.admin

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Phase 3b — sweeps time-bound staff access. Runs every 5 min REGARDLESS of any feature flag
 * (so a role with an expiry always lapses on schedule, and dual-control grant requests expire even
 * if dual-control is later turned off). RETENTION category; singleton lock prevents double-runs.
 */
@Component
class StaffAccessExpiryScheduler(
    private val staffAccessService: StaffAccessService,
    private val staffRoleGrantService: StaffRoleGrantService,
    private val executor: ScheduledJobExecutor,
) {
    @Scheduled(fixedDelay = 300_000)
    fun sweep() {
        executor.execute(
            JobConfig(
                name = "staff-access-expiry",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            staffAccessService.runExpirySweep()
            staffRoleGrantService.expireStaleRequests()
        }
    }
}
