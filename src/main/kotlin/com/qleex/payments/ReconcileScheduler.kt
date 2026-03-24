package com.qleex.payments

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

@Component
class ReconcileScheduler(
    private val paymentRepository: PaymentRepository,
    private val paymentService: PaymentService,
    private val providerPort: PaymentProviderPort,
    private val meterRegistry: MeterRegistry,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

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
            val staleThreshold = Instant.now().minus(30, ChronoUnit.MINUTES)
            val stalePending = paymentRepository.findPendingOlderThan(staleThreshold)
            if (stalePending.isEmpty()) return@execute

            // Alert: stale pending payments found — indicates provider delay or missed webhook
            meterRegistry.counter("payments.pending.stale").increment(stalePending.size.toDouble())

            var checked = 0
            var updated = 0
            var exceptions = 0

            stalePending.forEach { payment ->
                checked++
                try {
                    val details = providerPort.getPaymentDetails(payment.externalId!!)

                    when (details.status) {
                        ProviderPaymentStatus.SUCCEEDED -> {
                            val result = PaymentVerification.verify(details, payment)
                            if (!result.ok) {
                                log.error("Reconcile SECURITY: {} for payment {}", result.error, payment.id)
                                meterRegistry.counter("booking.payment.mismatch").increment()
                                meterRegistry.counter("reconcile.permanent_failure",
                                    "reason", result.reason!!.name.lowercase()).increment()
                            } else {
                                paymentService.markDepositCaptured(payment.externalId!!)
                                updated++
                                log.info("Reconcile: payment {} -> CAPTURED", payment.id)
                            }
                        }
                        ProviderPaymentStatus.CANCELED -> {
                            payment.status = PaymentStatus.CANCELED
                            payment.updatedAt = Instant.now()
                            paymentRepository.save(payment)
                            updated++
                            log.info("Reconcile: payment {} -> CANCELED", payment.id)
                        }
                        ProviderPaymentStatus.PENDING -> {
                            log.debug("Reconcile: payment {} still PENDING at provider", payment.id)
                        }
                        ProviderPaymentStatus.WAITING_FOR_CAPTURE -> {
                            if (payment.status != PaymentStatus.AUTHORIZED) {
                                payment.status = PaymentStatus.AUTHORIZED
                                payment.holdExpiresAt = details.expiresAt ?: payment.holdExpiresAt
                                payment.updatedAt = Instant.now()
                                paymentRepository.save(payment)
                                updated++
                                log.info("Reconcile: payment {} -> AUTHORIZED (waiting_for_capture, holdExpiresAt={})", payment.id, payment.holdExpiresAt)
                            }
                        }
                    }
                } catch (e: Exception) {
                    exceptions++
                    log.warn("Reconcile: failed to check payment {}: {}", payment.id, e.message)
                }
            }

            meterRegistry.counter("reconcile.checked").increment(checked.toDouble())
            meterRegistry.counter("reconcile.updated").increment(updated.toDouble())
            if (exceptions > 0) {
                meterRegistry.counter("reconcile.exceptions").increment(exceptions.toDouble())
            }
            log.info("Reconcile completed: checked={}, updated={}, exceptions={}", checked, updated, exceptions)
        }
    }
}
