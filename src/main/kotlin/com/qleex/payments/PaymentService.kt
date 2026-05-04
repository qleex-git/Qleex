package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.CancelledBy
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.payments.dto.TipEventData
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.CaptureMode
import com.qleex.payments.enums.PaymentMode
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Payment lifecycle: capture, void, refund dispatch, webhook status transitions, action resolution.
 *
 * **Owns**: Payment state machine (AUTHORIZED→CAPTURED/CANCELED/REFUNDED),
 * two-stage capture/void, payment action resolution for booking lifecycle events.
 *
 * **Delegates to**: [PaymentCreationService] for initiation, [PaymentQueryService] for reads,
 * [PaymentRefundService] for refunds, [PaymentFeeCalculator] for fee math.
 *
 * **Never**: Booking state transitions, booking read composition.
 */
@Service
class PaymentService(
    private val paymentRepository: PaymentRepository,
    private val providerPort: PaymentProviderPort,
    private val outboxService: OutboxService,
    private val paymentRefundService: PaymentRefundService,
    private val auditService: com.qleex.audit.AuditService,
    private val meterRegistry: MeterRegistry,
    private val reconfirmationIntentRepository: com.qleex.payments.repository.PaymentReconfirmationIntentRepository,
    private val receiptBuilder: PaymentReceiptBuilder,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val txNew = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    // --- Webhook status transitions ---

    /**
     * Called from webhook when T-Bank sends CONFIRMED notification.
     *
     * @param capturedAmountKopecks actual Amount from the T-Bank notification (kopecks).
     *        For partial capture this will be less than [Payment.amountKopecks].
     *        If null, falls back to [Payment.amountKopecks] (full capture, one-stage).
     */
    @Transactional
    fun markDepositCaptured(externalId: String, capturedAmountKopecks: Long? = null) {
        val payment = paymentRepository.findByExternalIdForUpdate(externalId) ?: return
        if (payment.status == PaymentStatus.CAPTURED) return  // idempotent
        val effectiveCaptured = capturedAmountKopecks ?: payment.amountKopecks
        payment.status = PaymentStatus.CAPTURED
        payment.capturedAmountKopecks = effectiveCaptured
        payment.capturedAt = Instant.now(clock)
        payment.updatedAt = Instant.now(clock)
        PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, effectiveCaptured)
        paymentRepository.save(payment)
        log.info("Payment {} (external: {}) marked CAPTURED", payment.id, externalId)

        if (payment.role == PaymentRole.TIP) {
            outboxService.publish(
                DomainEvent.TipReceived(
                    aggregateId = payment.id!!,
                    data = TipEventData(
                        tipPaymentId = payment.id!!,
                        bookingId = payment.booking.id!!,
                        masterId = payment.booking.master.id!!,
                        masterChatId = payment.booking.master.user.telegramMasterChatId,
                        clientName = payment.booking.client.name,
                        amountRubles = payment.amountKopecks / 100,
                        serviceName = payment.booking.service.name,
                    ),
                )
            )
        }
    }

    // --- Two-stage payment operations ---

    fun capturePayment(bookingId: UUID, amountKopecks: Long? = null) {
        val payment = txNew.execute {
            val p = paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT) ?: return@execute null
            if (p.status == PaymentStatus.CAPTURED) return@execute null  // idempotent
            if (p.status != PaymentStatus.AUTHORIZED)
                throw BusinessRuleException("Невозможно подтвердить платёж со статусом ${p.status}")
            // Generate persistent idempotency key if not already set
            if (p.captureIdempotencyKey == null) {
                p.captureIdempotencyKey = UUID.randomUUID()
                paymentRepository.save(p)
            }
            p
        } ?: return

        val externalId = requireNotNull(payment.externalId) {
            "Cannot capture payment ${payment.id}: externalId is null"
        }
        // 54-ФЗ: при двухстадийном платеже Confirm-Receipt имеет приоритет над Init-Receipt.
        // Передаём ту же позицию что в Init (DEPOSIT/TIP/...), сумма — фактическая capture.
        val captureReceipt = receiptBuilder.buildForCreate(
            payment.booking, amountKopecks ?: payment.amountKopecks, payment.role,
        )
        try {
            providerPort.capturePayment(
                externalId, amountKopecks, payment.captureIdempotencyKey.toString(), captureReceipt,
            )
            txNew.execute {
                val effectiveCaptured: Long = amountKopecks ?: payment.amountKopecks
                payment.status = PaymentStatus.CAPTURED
                payment.capturedAmountKopecks = effectiveCaptured
                payment.capturedAt = Instant.now(clock)
                payment.holdExpiresAt = null
                payment.updatedAt = Instant.now(clock)
                PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, effectiveCaptured)
                paymentRepository.save(payment)
            }
            meterRegistry.counter("payments.captured").increment()
            auditService.log("PAYMENT_CAPTURED", null, "PAYMENT", payment.id.toString())
            log.info("Payment {} captured (amount={})", payment.id, amountKopecks ?: "full")
        } catch (e: Exception) {
            // Capture failure recovery: query provider for actual status
            recoverFromCaptureFailure(payment, e)
        }
    }

    fun voidPayment(bookingId: UUID) {
        val payment = txNew.execute {
            val p = paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT) ?: return@execute null
            if (p.status == PaymentStatus.CANCELED) return@execute null  // idempotent
            if (p.status != PaymentStatus.AUTHORIZED)
                throw BusinessRuleException("Невозможно аннулировать платёж со статусом ${p.status}")
            // Generate persistent idempotency key if not already set
            if (p.cancelIdempotencyKey == null) {
                p.cancelIdempotencyKey = UUID.randomUUID()
                paymentRepository.save(p)
            }
            p
        } ?: return

        val externalId = requireNotNull(payment.externalId) {
            "Cannot void payment ${payment.id}: externalId is null"
        }
        try {
            providerPort.cancelPayment(externalId, payment.cancelIdempotencyKey.toString())
            txNew.execute {
                payment.status = PaymentStatus.CANCELED
                payment.holdExpiresAt = null
                payment.updatedAt = Instant.now(clock)
                paymentRepository.save(payment)
            }
            meterRegistry.counter("payments.voided").increment()
            auditService.log("PAYMENT_VOIDED", null, "PAYMENT", payment.id.toString())
            log.info("Payment {} voided", payment.id)
        } catch (e: Exception) {
            log.error("Void failed for payment {}: {}", payment.id, e.message)
            throw e
        }
    }

    fun partialCapture(bookingId: UUID, amountKopecks: Long) {
        require(amountKopecks > 0) { "Capture amount must be positive" }
        val payment = txNew.execute {
            val p = paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT) ?: return@execute null
            if (p.status == PaymentStatus.CAPTURED) return@execute null
            if (p.status != PaymentStatus.AUTHORIZED)
                throw BusinessRuleException("Невозможно частично подтвердить платёж со статусом ${p.status}")
            if (amountKopecks > p.amountKopecks)
                throw BusinessRuleException("Сумма подтверждения ($amountKopecks) превышает сумму авторизации (${p.amountKopecks})")
            // Generate persistent idempotency key if not already set
            if (p.captureIdempotencyKey == null) {
                p.captureIdempotencyKey = UUID.randomUUID()
                paymentRepository.save(p)
            }
            p
        } ?: return

        val partialCaptureExternalId = requireNotNull(payment.externalId) {
            "Cannot partially capture payment ${payment.id}: externalId is null"
        }
        // 54-ФЗ partial capture Receipt: сумма = фактический partial-amount.
        val partialReceipt = receiptBuilder.buildForCreate(payment.booking, amountKopecks, payment.role)
        try {
            providerPort.capturePayment(
                partialCaptureExternalId, amountKopecks, payment.captureIdempotencyKey.toString(), partialReceipt,
            )
            txNew.execute {
                payment.status = PaymentStatus.CAPTURED
                payment.capturedAmountKopecks = amountKopecks
                payment.capturedAt = Instant.now(clock)
                payment.holdExpiresAt = null
                payment.updatedAt = Instant.now(clock)
                // Fee is calculated on the actually captured (partial) amount
                PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, amountKopecks)
                paymentRepository.save(payment)
            }
            meterRegistry.counter("payments.partial_captured").increment()
            auditService.log("PAYMENT_PARTIAL_CAPTURED", null, "PAYMENT", payment.id.toString())
            log.info("Payment {} partially captured (amount={})", payment.id, amountKopecks)
        } catch (e: Exception) {
            recoverFromCaptureFailure(payment, e, intendedAmountKopecks = amountKopecks)
        }
    }

    /**
     * @param intendedAmountKopecks the amount that was sent to the provider for capture.
     *        For full capture this is null (→ falls back to payment.amountKopecks).
     *        For partial capture this is the partial amount.
     */
    private fun recoverFromCaptureFailure(payment: Payment, cause: Exception, intendedAmountKopecks: Long? = null) {
        val recoveryExternalId = payment.externalId
        if (recoveryExternalId == null) {
            log.error("Cannot recover capture for payment {}: externalId is null", payment.id)
            return
        }
        log.warn("Capture failed for payment {}, querying provider for actual status: {}", payment.id, cause.message)
        try {
            val providerStatus = providerPort.getPaymentStatus(recoveryExternalId)
            when (providerStatus) {
                ProviderPaymentStatus.SUCCEEDED -> {
                    txNew.execute {
                        val effectiveCaptured = intendedAmountKopecks ?: payment.capturedAmountKopecks ?: payment.amountKopecks
                        payment.status = PaymentStatus.CAPTURED
                        payment.capturedAmountKopecks = effectiveCaptured
                        payment.capturedAt = payment.capturedAt ?: Instant.now(clock)
                        payment.holdExpiresAt = null
                        payment.updatedAt = Instant.now(clock)
                        PaymentFeeCalculator.calculateAndSaveFeeForAmount(payment, effectiveCaptured)
                        paymentRepository.save(payment)
                    }
                    log.info("Capture recovery: payment {} actually succeeded", payment.id)
                }
                ProviderPaymentStatus.WAITING_FOR_CAPTURE -> {
                    log.warn("Capture recovery: payment {} still authorized, will retry later", payment.id)
                }
                ProviderPaymentStatus.CANCELED -> {
                    txNew.execute {
                        payment.status = PaymentStatus.CANCELED
                        payment.holdExpiresAt = null
                        payment.updatedAt = Instant.now(clock)
                        paymentRepository.save(payment)
                    }
                    log.warn("Capture recovery: payment {} was canceled at provider", payment.id)
                }
                else -> {
                    log.error("Capture recovery: payment {} in unknown state {}", payment.id, providerStatus)
                }
            }
        } catch (recoveryEx: Exception) {
            log.error("Capture recovery query also failed for payment {}: {}", payment.id, recoveryEx.message)
        }
    }

    // --- Payment action resolution ---

    fun resolveArrivalAction(booking: Booking): PaymentAction {
        val payment = paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.DEPOSIT) ?: return PaymentAction.NoAction
        return when (payment.status) {
            PaymentStatus.AUTHORIZED -> PaymentAction.CaptureFull
            PaymentStatus.CAPTURED -> PaymentAction.NoAction  // already captured (IMMEDIATE mode)
            else -> PaymentAction.NoAction
        }
    }

    fun resolvePaymentAction(booking: Booking, cancelledBy: CancelledBy?, isLate: Boolean): PaymentAction {
        val payment = paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.DEPOSIT) ?: return PaymentAction.NoAction
        val effectiveCaptureMode = payment.captureMode ?: CaptureMode.IMMEDIATE

        return when {
            // Master cancel or client non-late cancel: full refund/void
            cancelledBy == CancelledBy.MASTER || !isLate -> when (effectiveCaptureMode) {
                CaptureMode.TWO_STAGE -> if (payment.status == PaymentStatus.AUTHORIZED) PaymentAction.VoidAuth else PaymentAction.NoAction
                CaptureMode.IMMEDIATE -> if (payment.status ==
                    PaymentStatus.CAPTURED) PaymentAction.RefundFull(payment.amountKopecks) else PaymentAction.NoAction
            }
            // Client late cancel
            isLate -> when (booking.paymentMode) {
                PaymentMode.FULL_CARD -> when (effectiveCaptureMode) {
                    CaptureMode.TWO_STAGE -> if (payment.status == PaymentStatus.AUTHORIZED) {
                        PaymentAction.CaptureDeposit(payment.depositAmountKopecks ?: payment.amountKopecks)
                    } else {
                        PaymentAction.NoAction
                    }
                    CaptureMode.IMMEDIATE -> if (payment.status == PaymentStatus.CAPTURED && payment.depositAmountKopecks != null) {
                        val refundAmount = payment.amountKopecks - payment.depositAmountKopecks!!
                        if (refundAmount > 0) PaymentAction.RefundPartial(refundAmount) else PaymentAction.NoAction
                    } else {
                        PaymentAction.NoAction
                    }
                }
                PaymentMode.DEPOSIT_PLUS_CASH -> when (effectiveCaptureMode) {
                    CaptureMode.TWO_STAGE -> if (payment.status == PaymentStatus.AUTHORIZED) {
                        PaymentAction.CaptureDeposit(payment.amountKopecks)
                    } else {
                        PaymentAction.NoAction
                    }
                    CaptureMode.IMMEDIATE -> PaymentAction.NoAction  // deposit already captured
                }
            }
            else -> PaymentAction.NoAction
        }
    }

    fun resolveNoShowAction(booking: Booking): PaymentAction {
        val payment = paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.DEPOSIT) ?: return PaymentAction.NoAction
        val effectiveCaptureMode = payment.captureMode ?: CaptureMode.IMMEDIATE

        return when (booking.paymentMode) {
            PaymentMode.FULL_CARD -> when (effectiveCaptureMode) {
                CaptureMode.TWO_STAGE -> if (payment.status == PaymentStatus.AUTHORIZED) {
                    PaymentAction.CaptureDeposit(payment.depositAmountKopecks ?: payment.amountKopecks)
                } else {
                    PaymentAction.NoAction
                }
                CaptureMode.IMMEDIATE -> if (payment.status == PaymentStatus.CAPTURED && payment.depositAmountKopecks != null) {
                    val refundAmount = payment.amountKopecks - payment.depositAmountKopecks!!
                    if (refundAmount > 0) PaymentAction.RefundPartial(refundAmount) else PaymentAction.NoAction
                } else {
                    PaymentAction.NoAction
                }
            }
            PaymentMode.DEPOSIT_PLUS_CASH -> when (effectiveCaptureMode) {
                // TWO_STAGE hold must be captured to actually retain the deposit
                CaptureMode.TWO_STAGE -> if (payment.status == PaymentStatus.AUTHORIZED) {
                    PaymentAction.CaptureDeposit(payment.amountKopecks)
                } else {
                    PaymentAction.NoAction  // already captured or cancelled
                }
                CaptureMode.IMMEDIATE -> PaymentAction.NoAction  // deposit already captured
            }
        }
    }

    fun executePaymentAction(bookingId: UUID, action: PaymentAction) {
        when (action) {
            is PaymentAction.CaptureFull -> capturePayment(bookingId)
            is PaymentAction.CaptureDeposit -> partialCapture(bookingId, action.amountKopecks)
            is PaymentAction.VoidAuth -> voidPayment(bookingId)
            is PaymentAction.RefundFull -> paymentRefundService.refundPayment(bookingId, action.amountKopecks)
            is PaymentAction.RefundPartial -> paymentRefundService.refundPayment(bookingId, action.refundKopecks)
            PaymentAction.NoAction -> {}
        }
    }

    /**
     * Expire all PENDING reconfirmation intents whose expiresAt has passed.
     * @return the number of intents expired
     */
    @Transactional
    fun expireReconfirmationIntents(): Int {
        val now = Instant.now(clock)
        // F73: bounded page. Matches the scheduler's declarative batchSize=100.
        val expired = reconfirmationIntentRepository.findExpiredPendingIntents(
            now,
            org.springframework.data.domain.PageRequest.of(0, 100),
        )
        if (expired.isEmpty()) return 0
        expired.forEach { intent ->
            intent.status = "EXPIRED"
            intent.updatedAt = Instant.now(clock)
            reconfirmationIntentRepository.save(intent)
            meterRegistry.counter("reconfirmation_intents.expired").increment()
        }
        return expired.size
    }
}
