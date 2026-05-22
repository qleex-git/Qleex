package com.qleex.payments

import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.enums.RefundStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.provider.ProviderRefundStatus
import com.qleex.payments.repository.PaymentRepository
import com.qleex.payments.repository.RefundRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

data class ReconcileSummary(val checked: Int, val updated: Int, val errors: Int)

@Service
class PaymentReconciliationService(
    private val paymentRepository: PaymentRepository,
    private val paymentService: PaymentService,
    private val providerPort: PaymentProviderPort,
    private val refundRepository: RefundRepository,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @Value("\${app.payments.refund-reconcile-stale-minutes:10}") private val refundStaleMinutes: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun reconcileStalePayments(): ReconcileSummary {
        val staleThreshold = Instant.now(clock).minus(30, ChronoUnit.MINUTES)
        // B10 — pageable bound (500/tick). T-Bank outage builds backlog;
        // the remainder is picked up at the next scheduler tick.
        val stalePending = paymentRepository.findPendingOlderThan(
            staleThreshold,
            org.springframework.data.domain.PageRequest.of(0, 500),
        )
        if (stalePending.isEmpty()) return ReconcileSummary(0, 0, 0)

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
                        payment.updatedAt = Instant.now(clock)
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
                            payment.updatedAt = Instant.now(clock)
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

        return ReconcileSummary(checked, updated, exceptions)
    }

    @Transactional
    fun reconcilePendingRefunds(): Int {
        val threshold = Instant.now(clock).minus(refundStaleMinutes, ChronoUnit.MINUTES)
        val staleRefunds = refundRepository.findPendingWithProviderIdOlderThan(threshold)

        meterRegistry.gauge("refunds.pending.stale", staleRefunds.size.toDouble())

        if (staleRefunds.isEmpty()) return 0

        log.info("RefundReconcile: found {} stale PENDING refunds", staleRefunds.size)

        var resolved = 0
        for (refund in staleRefunds) {
            try {
                val details = providerPort.getRefundDetails(refund.providerRefundId!!)
                val newStatus = when (details.status) {
                    ProviderRefundStatus.SUCCEEDED -> RefundStatus.SUCCEEDED
                    ProviderRefundStatus.FAILED -> RefundStatus.FAILED
                    ProviderRefundStatus.PENDING -> continue // still pending at provider — retry next run
                }
                refund.status = newStatus
                refund.updatedAt = Instant.now(clock)
                refundRepository.save(refund)
                resolved++

                if (newStatus == RefundStatus.FAILED) {
                    meterRegistry.counter("refunds.failed").increment()
                    log.error(
                        "Refund {} FAILED at provider level (paymentId={})",
                        refund.id, refund.payment.id
                    )
                } else {
                    log.info("Refund {} reconciled -> SUCCEEDED (paymentId={})", refund.id, refund.payment.id)
                }
            } catch (e: Exception) {
                log.warn("Failed to reconcile refund {}: {}", refund.id, e.message)
            }
        }
        return resolved
    }
}
