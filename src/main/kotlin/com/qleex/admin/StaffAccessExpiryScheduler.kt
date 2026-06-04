package com.qleex.admin

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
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
    private val log = LoggerFactory.getLogger(StaffAccessExpiryScheduler::class.java)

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
            // Independent sweeps — a failure in one must not skip the other (they're separate txs).
            runCatching { staffAccessService.runExpirySweep() }
                .onFailure { log.error("staff role-expiry sweep failed: {}", it.message, it) }
            runCatching { staffRoleGrantService.expireStaleRequests() }
                .onFailure { log.error("grant-request expiry sweep failed: {}", it.message, it) }
        }
    }
}
