package com.qleex.payments

import com.qleex.payments.entity.Payment
import com.qleex.payments.entity.Refund
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.enums.RefundStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.RefundRequest
import com.qleex.payments.repository.PaymentRepository
import com.qleex.payments.repository.RefundRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Refund logic: deposit refund on cancellation, arbitrary-amount refund.
 *
 * Uses split-transaction pattern:
 * - TX1 (REQUIRES_NEW): pessimistic-lock payment, save Refund(PENDING), mark payment REFUNDED
 * - Provider call outside any transaction
 * - TX2 (REQUIRES_NEW): update Refund to SUCCEEDED or FAILED
 *
 * This ensures that if the provider call fails, a PENDING refund record exists
 * for [com.qleex.payments.RefundReconcileScheduler] to pick up.
 */
@Service
class PaymentRefundService(
    private val paymentRepository: PaymentRepository,
    private val refundRepository: RefundRepository,
    private val providerPort: PaymentProviderPort,
    private val auditService: com.qleex.audit.AuditService,
    private val meterRegistry: MeterRegistry,
    private val receiptBuilder: PaymentReceiptBuilder,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
    private val refundFailureNotifier: RefundFailureNotifier,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val txNew = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    fun refundDeposit(bookingId: UUID) {
        data class RefundContext(val payment: Payment, val refund: Refund)

        // TX1: read + guard + save PENDING refund + mark payment REFUNDED
        val ctx = txNew.execute {
            val payment = paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT) ?: return@execute null
            if (payment.status != PaymentStatus.CAPTURED) return@execute null

            // Invariant: prevent over-refund — count only SUCCEEDED refunds (not PENDING/FAILED)
            val effectiveCaptured = payment.capturedAmountKopecks ?: payment.amountKopecks
            val existingRefundTotal = refundRepository.sumSucceededAmountKopecksByPaymentId(payment.id!!)
            if (existingRefundTotal >= effectiveCaptured) {
                log.warn(
                    "Refund already fully processed for payment {} (existing={} kopecks, captured={} kopecks), skipping",
                    payment.id, existingRefundTotal, effectiveCaptured
                )
                return@execute null
            }

            val idempotencyKey = UUID.randomUUID()
            val refund = refundRepository.save(
                Refund(
                    payment = payment,
                    amountKopecks = effectiveCaptured,
                    providerRefundId = null,
                    idempotencyKey = idempotencyKey,
                    status = RefundStatus.PENDING,
                )
            )
            payment.status = PaymentStatus.REFUNDED
            payment.updatedAt = Instant.now(clock)
            paymentRepository.save(payment)
            RefundContext(payment, refund)
        } ?: return

        // Provider call outside any transaction
        if (ctx.payment.externalId != null) {
            val refundAmount = ctx.payment.capturedAmountKopecks ?: ctx.payment.amountKopecks
            val refundResp = try {
                providerPort.refundPayment(
                    RefundRequest(
                        idempotencyKey = ctx.refund.idempotencyKey,
                        externalId = ctx.payment.externalId!!,
                        amountKopecks = refundAmount,
                        receipt = receiptBuilder.buildForRefund(
                            ctx.payment.booking, refundAmount, ctx.payment.role,
                        ),
                    )
                )
            } catch (e: Exception) {
                // TX2: mark refund FAILED + revert payment to CAPTURED so retry is possible
                txNew.execute {
                    ctx.refund.status = RefundStatus.FAILED
                    ctx.refund.updatedAt = Instant.now(clock)
                    refundRepository.save(ctx.refund)
                    val freshPayment = paymentRepository.findById(ctx.payment.id!!).orElse(null)
                    if (freshPayment != null && freshPayment.status == PaymentStatus.REFUNDED) {
                        freshPayment.status = PaymentStatus.CAPTURED
                        freshPayment.updatedAt = Instant.now(clock)
                        paymentRepository.save(freshPayment)
                    }
                }
                log.error(
                    "Provider refund call failed for booking {}, refund {} marked FAILED, payment reverted to CAPTURED: {}",
                    bookingId, ctx.refund.id, e.message
                )
                // Best-effort staff notification — wires refund-failed-support
                // (previously a dead send path). Runs outside the @Transactional
                // wrapper so a notifier failure can't roll back the
                // refund-status-FAILED row above.
                runCatching { refundFailureNotifier.notifyFailure(ctx.refund, e.message) }
                    .onFailure { log.warn("refund-failed notification failed for {}: {}", ctx.refund.id, it.message) }
                return
            }

            // TX2: mark refund SUCCEEDED
            txNew.execute {
                ctx.refund.providerRefundId = refundResp.refundId
                ctx.refund.status = RefundStatus.SUCCEEDED
                ctx.refund.updatedAt = Instant.now(clock)
                refundRepository.save(ctx.refund)
            }
        } else {
            // No externalId (STUB mode) → mark SUCCEEDED directly
            txNew.execute {
                ctx.refund.status = RefundStatus.SUCCEEDED
                ctx.refund.updatedAt = Instant.now(clock)
                refundRepository.save(ctx.refund)
            }
        }
        log.info("Deposit refunded for booking {}", bookingId)
    }

    fun refundPayment(bookingId: UUID, amountKopecks: Long) {
        data class RefundCtx(val payment: Payment, val refund: Refund)

        val ctx = txNew.execute {
            val payment = paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT) ?: return@execute null
            if (payment.status != PaymentStatus.CAPTURED) return@execute null

            val existingRefundTotal = refundRepository.sumSucceededAmountKopecksByPaymentId(payment.id!!)
            val effectiveCaptured = payment.capturedAmountKopecks ?: payment.amountKopecks
            if (existingRefundTotal + amountKopecks > effectiveCaptured) {
                log.warn("Over-refund prevented for payment {} (existing={}, requested={}, captured={})", payment.id, existingRefundTotal, amountKopecks, effectiveCaptured)
                return@execute null
            }

            val idempotencyKey = UUID.randomUUID()
            val refund = refundRepository.save(
                Refund(
                    payment = payment,
                    amountKopecks = amountKopecks,
                    providerRefundId = null,
                    idempotencyKey = idempotencyKey,
                    status = RefundStatus.PENDING,
                )
            )
            // Only mark REFUNDED when the total refunded amount covers the entire captured sum.
            // For partial refunds (e.g., late-cancel deposit retention), keep CAPTURED so further
            // operations remain possible.
            if (existingRefundTotal + amountKopecks >= effectiveCaptured) {
                payment.status = PaymentStatus.REFUNDED
            }
            payment.updatedAt = Instant.now(clock)
            paymentRepository.save(payment)
            RefundCtx(payment, refund)
        } ?: return

        if (ctx.payment.externalId != null) {
            val refundResp = try {
                providerPort.refundPayment(
                    RefundRequest(
                        idempotencyKey = ctx.refund.idempotencyKey,
                        externalId = ctx.payment.externalId!!,
                        amountKopecks = amountKopecks,
                        receipt = receiptBuilder.buildForRefund(
                            ctx.payment.booking, amountKopecks, ctx.payment.role,
                        ),
                    )
                )
            } catch (e: Exception) {
                txNew.execute {
                    ctx.refund.status = RefundStatus.FAILED
                    ctx.refund.updatedAt = Instant.now(clock)
                    refundRepository.save(ctx.refund)
                    // Revert payment status if it was pre-emptively set to REFUNDED
                    val freshPayment = paymentRepository.findById(ctx.payment.id!!).orElse(null)
                    if (freshPayment != null && freshPayment.status == PaymentStatus.REFUNDED) {
                        freshPayment.status = PaymentStatus.CAPTURED
                        freshPayment.updatedAt = Instant.now(clock)
                        paymentRepository.save(freshPayment)
                    }
                }
                log.error("Provider refund call failed for booking {}, payment reverted to CAPTURED: {}", bookingId, e.message)
                runCatching { refundFailureNotifier.notifyFailure(ctx.refund, e.message) }
                    .onFailure { log.warn("refund-failed notification failed for {}: {}", ctx.refund.id, it.message) }
                return
            }

            txNew.execute {
                ctx.refund.providerRefundId = refundResp.refundId
                ctx.refund.status = RefundStatus.SUCCEEDED
                ctx.refund.updatedAt = Instant.now(clock)
                refundRepository.save(ctx.refund)
            }
        } else {
            txNew.execute {
                ctx.refund.status = RefundStatus.SUCCEEDED
                ctx.refund.updatedAt = Instant.now(clock)
                refundRepository.save(ctx.refund)
            }
        }

        val refundType = if (amountKopecks < ctx.payment.amountKopecks) "partial" else "full"
        meterRegistry.counter("payments.refunded", "type", refundType).increment()
        auditService.log("PAYMENT_REFUND_$refundType".uppercase(), null, "PAYMENT", ctx.payment.id.toString())
        log.info("Payment {} refunded {} kopecks ({})", ctx.payment.id, amountKopecks, refundType)
    }
}
