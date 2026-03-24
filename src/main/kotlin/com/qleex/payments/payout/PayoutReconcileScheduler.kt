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
class PayoutReconcileScheduler(
    private val payoutService: PayoutService,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payouts.reconcile-interval-ms:300000}")
    fun reconcile() {
        executor.execute(
            JobConfig(
                name = "payout-reconcile",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.PAYMENT,
                batchSize = 50,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            )
        ) {
            log.debug("Running payout reconciliation cycle")
            payoutService.reconcileProcessingPayouts()
        }
    }
}
