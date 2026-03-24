package com.qleex.payments

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
class BindingExpirationScheduler(
    private val savedPaymentMethodService: SavedPaymentMethodService,
    private val executor: ScheduledJobExecutor,
) {
    @Scheduled(fixedDelay = 60_000)
    fun expireBindingIntents() {
        executor.execute(
            JobConfig(
                name = "binding-expiration",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            savedPaymentMethodService.expireBindingIntents()
        }
    }
}
