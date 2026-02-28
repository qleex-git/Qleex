package com.qlee.payments

import com.qlee.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Retries payments stuck in CREATING state (provider call failed during [PaymentService.initiateDeposit]).
 * Uses the stored idempotencyKey so provider retries are safe.
 */
@Component
class CreatePaymentRetryScheduler(
    private val paymentRepository: PaymentRepository,
    private val paymentService: PaymentService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payments.creating-retry-interval:300000}")
    fun retryCreatingPayments() {
        val threshold = Instant.now().minus(5, ChronoUnit.MINUTES)
        val staleCreating = paymentRepository.findCreatingOlderThan(threshold)
        if (staleCreating.isEmpty()) return

        log.info("CreatePaymentRetryScheduler: found {} stale CREATING payments", staleCreating.size)

        staleCreating.forEach { payment ->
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
