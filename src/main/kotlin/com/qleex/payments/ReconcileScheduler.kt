package com.qleex.payments

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
@ConditionalOnProperty("app.payments.enabled", havingValue = "true")
class ReconcileScheduler(
    private val reconciliationService: PaymentReconciliationService,
    private val executor: ScheduledJobExecutor,
) {
    @Scheduled(fixedDelayString = "\${app.payments.reconcile-interval:3600000}")
    fun reconcile() {
        executor.execute(
            JobConfig(
                name = "reconcile",
                lockLease = Duration.ofMinutes(55),
                jobCategory = JobCategory.PAYMENT,
                batchSize = 100,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            )
        ) {
            reconciliationService.reconcileStalePayments()
        }
    }
}
