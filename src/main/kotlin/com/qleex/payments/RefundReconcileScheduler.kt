package com.qleex.payments

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderRefundStatus
import com.qleex.payments.repository.RefundRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Reconciles PENDING refunds that have a known providerRefundId but are older than [staleMinutes].
 *
 * A refund can remain PENDING if the provider response was not received (network failure between
 * TX1 and TX2 in [PaymentService.refundDeposit]). This scheduler polls the provider and resolves them.
 */
@Component
class RefundReconcileScheduler(
    private val refundRepository: RefundRepository,
    private val providerPort: PaymentProviderPort,
    private val executor: ScheduledJobExecutor,
    private val meterRegistry: MeterRegistry,
    @Value("\${app.payments.refund-reconcile-stale-minutes:10}") private val staleMinutes: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.payments.refund-reconcile-interval-ms:300000}")
    fun reconcilePendingRefunds() {
        executor.execute(
            JobConfig(
                name = "refund-reconcile",
                lockLease = Duration.ofMinutes(4),
                jobCategory = JobCategory.PAYMENT,
                batchSize = 50,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            )
        ) {
            doReconcile()
        }
    }

    @Transactional
    fun doReconcile() {
        val threshold = Instant.now().minus(staleMinutes, ChronoUnit.MINUTES)
        val staleRefunds = refundRepository.findPendingWithProviderIdOlderThan(threshold)

        meterRegistry.gauge("refunds.pending.stale", staleRefunds.size.toDouble())

        if (staleRefunds.isEmpty()) return

        log.info("RefundReconcileScheduler: found {} stale PENDING refunds", staleRefunds.size)

        for (refund in staleRefunds) {
            try {
                val details = providerPort.getRefundDetails(refund.providerRefundId!!)
                val newStatus = when (details.status) {
                    ProviderRefundStatus.SUCCEEDED -> "SUCCEEDED"
                    ProviderRefundStatus.FAILED -> "FAILED"
                    ProviderRefundStatus.PENDING -> continue // still pending at provider — retry next run
                }
                refund.status = newStatus
                refund.updatedAt = Instant.now()
                refundRepository.save(refund)

                if (newStatus == "FAILED") {
                    meterRegistry.counter("refunds.failed").increment()
                    log.error(
                        "Refund {} FAILED at provider level (paymentId={})",
                        refund.id, refund.payment.id
                    )
                } else {
                    log.info("Refund {} reconciled → SUCCEEDED (paymentId={})", refund.id, refund.payment.id)
                }
            } catch (e: Exception) {
                log.warn("Failed to reconcile refund {}: {}", refund.id, e.message)
            }
        }
    }
}
