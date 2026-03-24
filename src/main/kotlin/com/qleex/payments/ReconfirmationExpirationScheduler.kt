package com.qleex.payments

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.repository.PaymentReconfirmationIntentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant

@Component
class ReconfirmationExpirationScheduler(
    private val reconfirmationIntentRepository: PaymentReconfirmationIntentRepository,
    private val meterRegistry: MeterRegistry,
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
            doExpire()
        }
    }

    @Transactional
    fun doExpire() {
        val now = Instant.now()
        reconfirmationIntentRepository.findExpiredPendingIntents(now).forEach { intent ->
            intent.status = "EXPIRED"
            intent.updatedAt = Instant.now()
            reconfirmationIntentRepository.save(intent)
            meterRegistry.counter("reconfirmation_intents.expired").increment()
            log.info("Reconfirmation intent {} expired", intent.id)
        }
    }
}
