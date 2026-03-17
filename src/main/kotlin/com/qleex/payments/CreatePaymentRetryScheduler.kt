package com.qleex.payments

import com.qleex.common.lock.SchedulerLockService
import com.qleex.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Retries payments stuck in CREATING state (provider call failed during [PaymentService.initiateDeposit]).
 * Uses the stored idempotencyKey so provider retries are safe.
 *
 * Payments older than [creatingExpiryHours] are expired (marked FAILED) instead of retried,
 * because provider idempotency keys are only guaranteed for 24 hours.
 */
@Component
class CreatePaymentRetryScheduler(
    private val paymentRepository: PaymentRepository,
    private val paymentService: PaymentService,
    private val meterRegistry: MeterRegistry,
    private val schedulerLock: SchedulerLockService,
    @Value("\${app.payments.creating-expiry-hours:23}") private val creatingExpiryHours: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payments.creating-retry-interval:300000}")
    fun retryCreatingPayments() {
        schedulerLock.withLock("create-payment-retry", Duration.ofMinutes(4)) {
            val threshold = Instant.now().minus(5, ChronoUnit.MINUTES)
            val staleCreating = paymentRepository.findCreatingOlderThan(threshold)
            if (staleCreating.isEmpty()) return@withLock

            log.info("CreatePaymentRetryScheduler: found {} stale CREATING payments", staleCreating.size)

            val expiryThreshold = Instant.now().minus(creatingExpiryHours, ChronoUnit.HOURS)

            staleCreating.forEach { payment ->
                // Provider idempotency window is 24h: expire payments whose key is too old to reuse safely
                if ((payment.createdAt ?: Instant.EPOCH) < expiryThreshold) {
                    log.warn(
                        "CREATING payment {} is older than {}h, expiring instead of retrying",
                        payment.id, creatingExpiryHours
                    )
                    paymentService.expireCreatingPayment(payment)
                    meterRegistry.counter("payments.creating.expired").increment()
                    return@forEach
                }

                try {
                    paymentService.retryCreatingPayment(payment)
                    meterRegistry.counter("create_payment.retry").increment()
                } catch (e: Exception) {
                    meterRegistry.counter("create_payment.failed").increment()
                    log.error("Retry failed for CREATING payment {}: {}", payment.id, e.message)
                }
            }
        }
    }
}
