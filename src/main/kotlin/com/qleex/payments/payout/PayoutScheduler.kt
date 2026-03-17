package com.qleex.payments.payout

import com.qleex.common.lock.SchedulerLockService
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
@ConditionalOnProperty("app.payouts.enabled", havingValue = "true")
class PayoutScheduler(
    private val payoutService: PayoutService,
    private val schedulerLock: SchedulerLockService,
    private val properties: PayoutProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payouts.scheduler-interval-ms:1800000}")
    fun processEligible() {
        schedulerLock.withLock("payout-process", Duration.ofMinutes(28)) {
            log.debug("Running payout processing cycle")
            payoutService.createPendingPayouts()
            payoutService.processEligiblePayouts(properties.batchSize)
        }
    }
}
