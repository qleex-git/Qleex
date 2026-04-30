package com.qleex.common.lifecycle

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.MasterProfileLifecycleService
import com.qleex.salons.SalonLifecycleService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Finalizes soft-deleted master + salon profiles whose grace window
 * expired. Runs daily at 03:30 UTC.
 *
 * Wired through [ScheduledJobExecutor] (W3.9 part 1 follow-up):
 * registers the run in `/actuator/schedulers` and uses singleton-lock
 * semantics so concurrent pods don't double-process. The inner
 * try/catch per service is intentional — `failureMode = CONTINUE_PER_ITEM`
 * declares that one service's failure must NOT swallow the other
 * service's cleanup; the executor itself doesn't enforce that, the
 * caller owns the per-item-continue contract.
 */
@Component
class ProfileDeletionFinalizer(
    private val masterProfileLifecycleService: MasterProfileLifecycleService,
    private val salonLifecycleService: SalonLifecycleService,
    private val executor: ScheduledJobExecutor,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 30 3 * * *")
    fun finalizeExpiredDeletions() {
        executor.execute(
            JobConfig(
                name = "profile-deletion-finalizer",
                lockLease = Duration.ofMinutes(15),
                jobCategory = JobCategory.LIFECYCLE,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            log.info("Starting profile deletion finalization")
            try {
                masterProfileLifecycleService.finalizeExpiredDeletions()
            } catch (e: Exception) {
                log.error("Error finalizing master profile deletions", e)
            }
            try {
                salonLifecycleService.finalizeExpiredDeletions()
            } catch (e: Exception) {
                log.error("Error finalizing salon deletions", e)
            }
            log.info("Profile deletion finalization complete")
        }
    }
}
