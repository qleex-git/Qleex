package com.qleex.payments

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Retries payments stuck in CREATING state (provider call failed during [PaymentCreationService.initiateDeposit]).
 * Uses the stored idempotencyKey so provider retries are safe.
 *
 * Payments older than [creatingExpiryHours] are expired (marked FAILED) instead of retried,
 * because provider idempotency keys are only guaranteed for 24 hours.
 */
@OnPaymentsEnabled
class CreatePaymentRetryScheduler(
    private val paymentRepository: PaymentRepository,
    private val paymentCreationService: PaymentCreationService,
    private val meterRegistry: MeterRegistry,
    private val executor: ScheduledJobExecutor,
    private val clock: Clock,
    @Value("\${app.payments.creating-expiry-hours:23}") private val creatingExpiryHours: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payments.creating-retry-interval:300000}")
    fun retryCreatingPayments() {
        executor.execute(
            JobConfig(
                name = "create-payment-retry",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.PAYMENT,
                batchSize = 50,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            )
        ) {
            val threshold = Instant.now(clock).minus(5, ChronoUnit.MINUTES)
            // B10 — pageable bound. 500/tick keeps heap predictable even
            // when a long T-Bank outage piles up CREATING rows.
            val staleCreating = paymentRepository.findCreatingOlderThan(
                threshold,
                org.springframework.data.domain.PageRequest.of(0, 500),
            )
            if (staleCreating.isEmpty()) return@execute

            log.info("CreatePaymentRetryScheduler: found {} stale CREATING payments", staleCreating.size)

            val expiryThreshold = Instant.now(clock).minus(creatingExpiryHours, ChronoUnit.HOURS)

            staleCreating.forEach { payment ->
                // Provider idempotency window is 24h: expire payments whose key is too old to reuse safely
                if ((payment.createdAt ?: Instant.EPOCH) < expiryThreshold) {
                    log.warn(
                        "CREATING payment {} is older than {}h, expiring instead of retrying",
                        payment.id, creatingExpiryHours
                    )
                    paymentCreationService.expireCreatingPayment(payment)
                    meterRegistry.counter("payments.creating.expired").increment()
                    return@forEach
                }

                try {
                    paymentCreationService.retryCreatingPayment(payment)
                    meterRegistry.counter("create_payment.retry").increment()
                } catch (e: Exception) {
                    meterRegistry.counter("create_payment.failed").increment()
                    log.error("Retry failed for CREATING payment {}: {}", payment.id, e.message)
                }
            }
        }
    }
}
