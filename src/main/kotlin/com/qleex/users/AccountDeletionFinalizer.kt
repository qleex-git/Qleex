package com.qleex.users

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
class AccountDeletionFinalizer(
    private val svc: AccountDeletionService,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${app.scheduling.deletion-finalize-cron:0 0 3 * * *}")
    fun run() {
        executor.execute(
            JobConfig(
                name = "account-deletion",
                lockLease = Duration.ofMinutes(30),
                jobCategory = JobCategory.RETENTION,
                batchSize = 50,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            log.info("Account deletion finalization started")
            svc.finalizeExpiredDeletions()
            log.info("Account deletion finalization completed")
        }
    }
}
