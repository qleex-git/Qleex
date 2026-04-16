package com.qleex.payments

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Reconciles PENDING refunds that have a known providerRefundId but are stale.
 *
 * A refund can remain PENDING if the provider response was not received (network failure between
 * TX1 and TX2 in [PaymentRefundService.refundDeposit]). This scheduler polls the provider and resolves them.
 */
@Component
@ConditionalOnProperty("app.payments.enabled", havingValue = "true")
class RefundReconcileScheduler(
    private val reconciliationService: PaymentReconciliationService,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payments.refund-reconcile-interval-ms:300000}")
    fun reconcilePendingRefunds() {
        executor.execute(
            JobConfig(
                name = "refund-reconcile",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.PAYMENT,
                batchSize = 50,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            )
        ) {
            val count = reconciliationService.reconcilePendingRefunds()
            if (count > 0) log.info("refund-reconcile: resolved {} refunds", count)
        }
    }
}
