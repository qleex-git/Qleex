package com.qleex.payments.payout

import com.qleex.common.lock.SchedulerLockService
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
@ConditionalOnProperty("app.payouts.enabled", havingValue = "true")
class PayoutReconcileScheduler(
    private val payoutService: PayoutService,
    private val schedulerLock: SchedulerLockService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payouts.reconcile-interval-ms:300000}")
    fun reconcile() {
        schedulerLock.withLock("payout-reconcile", Duration.ofMinutes(4)) {
            log.debug("Running payout reconciliation cycle")
            payoutService.reconcileProcessingPayouts()
        }
    }
}
