package com.qleex.payments

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

// Retention-only: marks stale reconfirmation intents EXPIRED in DB (no provider call).
// Runs regardless of `app.payments.enabled`.
@Component
class ReconfirmationExpirationScheduler(
    private val paymentService: PaymentService,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 60_000)
    fun expireReconfirmationIntents() {
        executor.execute(
            JobConfig(
                name = "reconfirmation-expiration",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.PAYMENT,
                batchSize = 100, // declarative — not enforced by executor
                failureMode = FailureMode.FAIL_FAST, // declarative — not enforced by executor
            ),
        ) {
            val count = paymentService.expireReconfirmationIntents()
            if (count > 0) log.info("Expired {} reconfirmation intents", count)
        }
    }
}
