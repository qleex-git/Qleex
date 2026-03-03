package com.qleex.payments

import com.qleex.common.lock.SchedulerLockService
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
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
    private val schedulerLock: SchedulerLockService,
    @Value("\${app.payments.yookassa.shop-id:}") private val expectedAccountId: String = "",
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payments.reconcile-interval:3600000}")
    fun reconcile() {
        schedulerLock.withLock("reconcile", Duration.ofMinutes(55)) {
            val staleThreshold = Instant.now().minus(30, ChronoUnit.MINUTES)
            val stalePending = paymentRepository.findPendingOlderThan(staleThreshold)
            if (stalePending.isEmpty()) return@withLock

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
                            // Verify amount — STUB sentinel: amountKopecks=0 means skip
                            val amountOk = details.amountKopecks == 0 || details.amountKopecks == payment.amountKopecks

                            // Verify currency
                            val currencyOk = details.currency == "RUB"

                            // Verify metadata.booking_id — empty metadata (STUB) means skip
                            val metaBookingId = details.metadata["booking_id"]
                            val bookingIdOk = metaBookingId == null || metaBookingId == payment.booking.id.toString()

                            // Verify recipient.account_id — skip if not returned or not configured
                            val recipientOk = details.recipientAccountId == null
                                || expectedAccountId.isBlank()
                                || details.recipientAccountId == expectedAccountId

                            if (!amountOk) {
                                log.error(
                                    "Reconcile SECURITY: amount mismatch for payment {} — expected {}, got {}",
                                    payment.id, payment.amountKopecks, details.amountKopecks
                                )
                                meterRegistry.counter("booking.payment.mismatch").increment()
                                meterRegistry.counter("reconcile.permanent_failure").increment()
                            } else if (!currencyOk) {
                                log.error(
                                    "Reconcile SECURITY: unexpected currency {} for payment {}",
                                    details.currency, payment.id
                                )
                                meterRegistry.counter("booking.payment.mismatch").increment()
                                meterRegistry.counter("reconcile.permanent_failure").increment()
                            } else if (!bookingIdOk) {
                                log.error(
                                    "Reconcile SECURITY: booking_id mismatch for payment {} — expected {}, got {}",
                                    payment.id, payment.booking.id, metaBookingId
                                )
                                meterRegistry.counter("booking.payment.mismatch").increment()
                                meterRegistry.counter("reconcile.permanent_failure").increment()
                            } else if (!recipientOk) {
                                log.error(
                                    "Reconcile SECURITY: recipient account mismatch for payment {} — expected {}, got {}",
                                    payment.id, expectedAccountId, details.recipientAccountId
                                )
                                meterRegistry.counter("booking.payment.mismatch").increment()
                                meterRegistry.counter("reconcile.permanent_failure", "reason", "recipient_mismatch").increment()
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
