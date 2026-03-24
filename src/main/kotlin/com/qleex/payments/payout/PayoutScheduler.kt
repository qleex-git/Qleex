package com.qleex.payments.payout

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
@ConditionalOnProperty("app.payouts.enabled", havingValue = "true")
class PayoutScheduler(
    private val payoutService: PayoutService,
    private val executor: ScheduledJobExecutor,
    private val properties: PayoutProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payouts.scheduler-interval-ms:1800000}")
    fun processEligible() {
        executor.execute(
            JobConfig(
                name = "payout-process",
                lockLease = Duration.ofMinutes(28),
                jobCategory = JobCategory.PAYMENT,
                batchSize = 50,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            )
        ) {
            log.debug("Running payout processing cycle")
            payoutService.createPendingPayouts()
            payoutService.processEligiblePayouts(properties.batchSize)
        }
    }
}
