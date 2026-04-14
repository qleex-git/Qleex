// TODO: Split PaymentService (~1060 lines) into smaller focused services:
//  - PaymentCreationService (initiation, idempotency)
//  - PaymentWebhookService (callback handling, status transitions)
//  - PaymentQueryService (lookups, history)
//  - RefundService (refund logic)
package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.CancelledBy
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.payments.dto.EarningsDto
import com.qleex.payments.dto.RevenueByDayDto
import com.qleex.payments.dto.TipEventData
import com.qleex.payments.entity.Payment
import com.qleex.payments.entity.Refund
import com.qleex.payments.enums.CaptureMode
import com.qleex.payments.enums.PaymentMode
import com.qleex.payments.enums.PaymentProvider
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.CreatePaymentRequest
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.provider.RefundRequest
import com.qleex.payments.provider.TBankProperties
import com.qleex.payments.repository.PaymentRepository
import com.qleex.payments.repository.RefundRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.math.roundToInt

data class InitiateDepositResult(
    val paymentId: UUID,
    val confirmationUrl: String?,
    val autopayCompleted: Boolean = false,
    val requiresReconfirmation: Boolean = false,
    val reconfirmationIntentId: UUID? = null,
)

data class DepositOptions(
    val savedPaymentMethodId: UUID? = null,
    val savePaymentMethod: Boolean = false,
    val deviceId: String? = null,
    val userId: UUID? = null,
    val clientIp: String? = null,
    val userAgent: String? = null,
) {
    init {
        require(!(savedPaymentMethodId != null && savePaymentMethod)) {
            "Cannot save payment method when using already saved card"
        }
        require(!(savedPaymentMethodId != null && userId == null)) {
            "userId required when using saved payment method"
        }
    }
    companion object { val NONE = DepositOptions() }
}

data class TipOptions(
    val savedPaymentMethodId: UUID? = null,
    val deviceId: String? = null,
    val userId: UUID? = null,
    val clientIp: String? = null,
    val userAgent: String? = null,
) {
    companion object { val NONE = TipOptions() }
}

sealed class DepositFlow {
    data object RedirectPlain : DepositFlow()
    data object RedirectSaveDuringPay : DepositFlow()
    data class AutopaySavedMethod(val method: com.qleex.payments.entity.SavedPaymentMethod) : DepositFlow()
    data class ReconfirmationRequired(val method: com.qleex.payments.entity.SavedPaymentMethod) : DepositFlow()
}

/**
 * Payment lifecycle owner: capture, void, refund, reconciliation, webhook integration.
 *
 * **Owns**: Payment state machine (CREATING->AUTHORIZED->CAPTURED/CANCELED/REFUNDED),
 * deposit initiation, tip initiation, provider interaction, fee calculation.
 *
 * **Never**: Booking state transitions, booking read composition.
 *
 * **Idempotency**: capturePayment/voidPayment use FOR UPDATE + status check.
 * T-Bank idempotency via stored idempotencyKey/captureIdempotencyKey.
 */
@Service
class PaymentService(
    private val paymentRepository: PaymentRepository,
    private val refundRepository: RefundRepository,
    private val providerPort: PaymentProviderPort,
    private val appUrlProperties: AppUrlProperties,
    private val outboxService: OutboxService,
    private val savedPaymentMethodService: SavedPaymentMethodService,
    private val deviceTrustService: DeviceTrustService,
    private val autopayProperties: AutopayProperties,
    private val deviceTrustProperties: DeviceTrustProperties,
    private val reconfirmationIntentRepository: com.qleex.payments.repository.PaymentReconfirmationIntentRepository,
    private val auditService: com.qleex.audit.AuditService,
    private val meterRegistry: MeterRegistry,
    private val paymentFlowProperties: PaymentFlowProperties,
    private val tBankProperties: TBankProperties,
    transactionManager: PlatformTransactionManager,
) {
    companion object {
        const val PAYMENT_RETURN_PATH = "/bookings/payment-return"
    }
    private val depositPercent get() = paymentFlowProperties.depositPercent
    private val providerName get() = paymentFlowProperties.provider

    private val log = LoggerFactory.getLogger(javaClass)

    private fun resolveReturnUrl(): String =
        appUrlProperties.clientUrl(PAYMENT_RETURN_PATH)

    private val tx = TransactionTemplate(transactionManager)
    private val txNew = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    fun initiateDeposit(booking: Booking, options: DepositOptions = DepositOptions.NONE): InitiateDepositResult {
        // Idempotency: if a payment already exists for this booking+role, return it
        paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.DEPOSIT)?.let { existing ->
            log.info("Payment already exists for booking {} (paymentId={}), returning idempotent result", booking.id, existing.id)
            return InitiateDepositResult(existing.id!!, existing.confirmationUrl)
        }

        // Calculate payment amount from booking snapshots (discount applied for FULL_CARD promo)
        val effectivePrice = booking.servicePriceSnapshotKopecks - booking.discountAmountKopecks
        val paymentAmountKopecks = when (booking.paymentMode) {
            PaymentMode.FULL_CARD -> effectivePrice
            PaymentMode.DEPOSIT_PLUS_CASH -> (booking.servicePriceSnapshotKopecks * booking.depositPercentSnapshot / 100.0).roundToInt()
        }
        val depositAmountKopecks = (booking.servicePriceSnapshotKopecks * booking.depositPercentSnapshot / 100.0).roundToInt()

        // Determine capture mode based on time until booking
        val daysUntilBooking = Duration.between(Instant.now(), booking.startsAt).toDays()
        val captureMode = if (daysUntilBooking <= 7) CaptureMode.TWO_STAGE else CaptureMode.IMMEDIATE

        val idempotencyKey = UUID.randomUUID()
        val provider = runCatching { PaymentProvider.valueOf(providerName) }.getOrDefault(PaymentProvider.STUB)
        val merchantCustomerId = booking.client.id.toString()

        // Resolve deposit flow
        val flow = resolveDepositFlow(options)

        // Phase 1: Persist CREATING state and commit
        val savedMethod = when (flow) {
            is DepositFlow.AutopaySavedMethod -> flow.method
            is DepositFlow.ReconfirmationRequired -> flow.method
            else -> null
        }

        val payment = try {
            tx.execute {
                paymentRepository.save(
                    Payment(
                        booking = booking,
                        amountKopecks = paymentAmountKopecks,
                        role = PaymentRole.DEPOSIT,
                        status = PaymentStatus.CREATING,
                        provider = provider,
                        idempotencyKey = idempotencyKey,
                        // NOTE: reads live master.platformFeePercent, not booking-time snapshot.
                        // Acceptable: fee changes are admin-only and rare. If needed, snapshot
                        // platformFeePercent on Booking entity at creation time.
                        platformFeePercentSnapshot = booking.master.platformFeePercent,
                        captureMode = captureMode,
                        depositAmountKopecks = depositAmountKopecks,
                        savedPaymentMethod = savedMethod,
                        savePaymentMethodRequested = options.savePaymentMethod,
                        deviceId = options.deviceId,
                    )
                )
            }!!
        } catch (e: DataIntegrityViolationException) {
            log.info("Concurrent deposit initiation for booking {}, returning existing payment", booking.id)
            val existing = paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.DEPOSIT) ?: throw e
            return InitiateDepositResult(existing.id!!, existing.confirmationUrl)
        }

        // Phase 2: Call external provider
        val resp = try {
            when (flow) {
                is DepositFlow.AutopaySavedMethod -> {
                    auditService.log("AUTOPAY_ATTEMPTED", options.userId, "PAYMENT", payment.id.toString())
                    providerPort.createPayment(
                        CreatePaymentRequest(
                            idempotencyKey = idempotencyKey,
                            amountKopecks = paymentAmountKopecks,
                            description = "Депозит: ${booking.service.name} — ${booking.master.displayName}",
                            returnUrl = resolveReturnUrl(),
                            metadata = mapOf("booking_id" to booking.id.toString(), "payment_role" to "DEPOSIT"),
                            paymentMethodId = flow.method.providerPaymentMethodId,
                            merchantCustomerId = merchantCustomerId,
                            capture = captureMode == CaptureMode.IMMEDIATE,
                        )
                    )
                }
                is DepositFlow.ReconfirmationRequired -> {
                    providerPort.createPayment(
                        CreatePaymentRequest(
                            idempotencyKey = idempotencyKey,
                            amountKopecks = paymentAmountKopecks,
                            description = "Депозит: ${booking.service.name} — ${booking.master.displayName}",
                            returnUrl = resolveReturnUrl(),
                            metadata = mapOf("booking_id" to booking.id.toString(), "payment_role" to "DEPOSIT"),
                            merchantCustomerId = merchantCustomerId,
                            capture = captureMode == CaptureMode.IMMEDIATE,
                        )
                    )
                }
                is DepositFlow.RedirectSaveDuringPay -> {
                    providerPort.createPayment(
                        CreatePaymentRequest(
                            idempotencyKey = idempotencyKey,
                            amountKopecks = paymentAmountKopecks,
                            description = "Депозит: ${booking.service.name} — ${booking.master.displayName}",
                            returnUrl = resolveReturnUrl(),
                            metadata = mapOf("booking_id" to booking.id.toString(), "payment_role" to "DEPOSIT"),
                            savePaymentMethod = true,
                            merchantCustomerId = merchantCustomerId,
                            capture = captureMode == CaptureMode.IMMEDIATE,
                        )
                    )
                }
                DepositFlow.RedirectPlain -> {
                    providerPort.createPayment(
                        CreatePaymentRequest(
                            idempotencyKey = idempotencyKey,
                            amountKopecks = paymentAmountKopecks,
                            description = "Депозит: ${booking.service.name} — ${booking.master.displayName}",
                            returnUrl = resolveReturnUrl(),
                            metadata = mapOf("booking_id" to booking.id.toString(), "payment_role" to "DEPOSIT"),
                            merchantCustomerId = merchantCustomerId,
                            capture = captureMode == CaptureMode.IMMEDIATE,
                        )
                    )
                }
            }
        } catch (e: Exception) {
            log.error("Provider call failed for payment {}, booking {}: {}", payment.id, booking.id, e.message)
            throw e
        }

        // Phase 3: Update payment with provider result
        val status = when (resp.status) {
            ProviderPaymentStatus.SUCCEEDED -> PaymentStatus.CAPTURED
            ProviderPaymentStatus.WAITING_FOR_CAPTURE -> PaymentStatus.AUTHORIZED
            else -> PaymentStatus.PENDING
        }
        val safeConfirmationUrl = validateConfirmationUrl(resp.confirmationUrl)
        val isAutopay = flow is DepositFlow.AutopaySavedMethod && status == PaymentStatus.CAPTURED

        // Create reconfirmation intent if needed
        var reconfirmationIntentId: UUID? = null
        if (flow is DepositFlow.ReconfirmationRequired) {
            val intent = tx.execute {
                reconfirmationIntentRepository.save(
                    com.qleex.payments.entity.PaymentReconfirmationIntent(
                        user = booking.client,
                        booking = booking,
                        savedPaymentMethod = flow.method,
                        deviceId = options.deviceId,
                        providerIdempotenceKey = idempotencyKey,
                        payment = payment,
                        expiresAt = Instant.now().plus(
                            deviceTrustProperties.reconfirmationExpirationMinutes,
                            java.time.temporal.ChronoUnit.MINUTES
                        ),
                    )
                )
            }!!
            reconfirmationIntentId = intent.id
            auditService.log("CARD_RECONFIRMATION_REQUIRED", options.userId, "PAYMENT", payment.id.toString())
        }

        tx.execute {
            payment.externalId = resp.externalId
            payment.confirmationUrl = safeConfirmationUrl
            payment.status = status
            payment.holdExpiresAt = resp.expiresAt
            payment.updatedAt = Instant.now()
            if (reconfirmationIntentId != null) {
                payment.reconfirmationIntent = reconfirmationIntentRepository.findById(reconfirmationIntentId).orElse(null)
            }
            if (status == PaymentStatus.CAPTURED) calculateAndSaveFee(payment)
            paymentRepository.save(payment)
        }

        if (status == PaymentStatus.AUTHORIZED) {
            meterRegistry.counter("payments.authorized").increment()
        }

        if (isAutopay) {
            auditService.log("AUTOPAY_SUCCEEDED", options.userId, "PAYMENT", payment.id.toString())
            savedPaymentMethodService.markUsed(savedMethod!!.id!!)
            if (options.deviceId != null && options.userId != null) {
                deviceTrustService.renewTrust(options.userId, options.deviceId)
            }
        }

        return InitiateDepositResult(
            paymentId = payment.id!!,
            confirmationUrl = safeConfirmationUrl,
            autopayCompleted = isAutopay,
            requiresReconfirmation = flow is DepositFlow.ReconfirmationRequired,
            reconfirmationIntentId = reconfirmationIntentId,
        )
    }

    private fun resolveDepositFlow(options: DepositOptions): DepositFlow {
        if (options.savedPaymentMethodId != null && options.userId != null) {
            val method = savedPaymentMethodService.getActiveForUser(options.userId, options.savedPaymentMethodId)
            if (autopayProperties.enabled &&
                options.deviceId != null &&
                deviceTrustService.isTrustedForSavedPayments(options.userId, options.deviceId, options.clientIp, options.userAgent)
            ) {
                return DepositFlow.AutopaySavedMethod(method)
            }
            return DepositFlow.ReconfirmationRequired(method)
        }
        if (options.savePaymentMethod) {
            return DepositFlow.RedirectSaveDuringPay
        }
        return DepositFlow.RedirectPlain
    }

    /**
     * Called by [CreatePaymentRetryScheduler] when a CREATING payment's idempotencyKey has expired
     * (older than 23h — provider idempotency window is 24h).
     * Marks the payment FAILED so it will not be retried with a stale key.
     */
    @Transactional
    fun expireCreatingPayment(payment: Payment) {
        payment.status = PaymentStatus.FAILED
        payment.updatedAt = Instant.now()
        paymentRepository.save(payment)
        log.warn(
            "CREATING payment {} expired (idempotencyKey older than 23h), marked FAILED",
            payment.id
        )
    }

    /**
     * Called by [CreatePaymentRetryScheduler] for payments stuck in CREATING state.
     * Uses the stored idempotencyKey so the provider call is idempotent.
     */
    @Transactional
    fun retryCreatingPayment(payment: Payment) {
        val idempotencyKey = payment.idempotencyKey ?: run {
            log.warn("CREATING payment {} has no idempotencyKey, cannot retry", payment.id)
            return
        }

        val resp = providerPort.createPayment(
            CreatePaymentRequest(
                idempotencyKey = idempotencyKey,
                amountKopecks = payment.amountKopecks,
                description = "Депозит: ${payment.booking.service.name} — ${payment.booking.master.displayName}",
                returnUrl = resolveReturnUrl(),
                metadata = mapOf(
                    "booking_id" to payment.booking.id.toString(),
                    "payment_role" to payment.role.name,
                ),
            )
        )

        val status = when (resp.status) {
            ProviderPaymentStatus.SUCCEEDED -> PaymentStatus.CAPTURED
            ProviderPaymentStatus.WAITING_FOR_CAPTURE -> PaymentStatus.AUTHORIZED
            else -> PaymentStatus.PENDING
        }
        payment.externalId = resp.externalId
        payment.confirmationUrl = validateConfirmationUrl(resp.confirmationUrl)
        payment.status = status
        payment.holdExpiresAt = resp.expiresAt ?: payment.holdExpiresAt
        payment.updatedAt = Instant.now()
        if (status == PaymentStatus.CAPTURED) calculateAndSaveFee(payment)
        paymentRepository.save(payment)

        log.info("CREATING payment {} retried successfully → {} (externalId={})", payment.id, status, resp.externalId)
    }

    @Transactional
    fun markDepositCaptured(externalId: String) {
        val payment = paymentRepository.findByExternalIdForUpdate(externalId) ?: return
        if (payment.status == PaymentStatus.CAPTURED) return  // idempotent
        payment.status = PaymentStatus.CAPTURED
        payment.capturedAmountKopecks = payment.amountKopecks
        payment.capturedAt = Instant.now()
        payment.updatedAt = Instant.now()
        calculateAndSaveFee(payment)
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

    /**
     * Initiates a deposit refund using split-transaction pattern:
     * - TX1 (REQUIRES_NEW): pessimistic-lock payment, check guards, save Refund(PENDING), mark payment REFUNDED — committed before provider call
     * - Provider call outside any transaction
     * - TX2 (REQUIRES_NEW): update Refund to SUCCEEDED or FAILED
     *
     * This ensures that if the provider call fails, a PENDING refund record exists for [RefundReconcileScheduler] to pick up.
     * The payment is marked REFUNDED in TX1 so cancellation is not rolled back even if the refund itself fails.
     */
    fun refundDeposit(bookingId: UUID) {
        data class RefundContext(val payment: Payment, val refund: Refund)

        // TX1: read + guard + save PENDING refund + mark payment REFUNDED
        val ctx = txNew.execute {
            val payment = paymentRepository.findByBookingIdForUpdate(bookingId) ?: return@execute null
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
                    status = "PENDING",
                )
            )
            payment.status = PaymentStatus.REFUNDED
            payment.updatedAt = Instant.now()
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
                    )
                )
            } catch (e: Exception) {
                // TX2: mark refund FAILED — RefundReconcileScheduler will detect and investigate
                txNew.execute {
                    ctx.refund.status = "FAILED"
                    ctx.refund.updatedAt = Instant.now()
                    refundRepository.save(ctx.refund)
                }
                log.error(
                    "Provider refund call failed for booking {}, refund {} marked FAILED: {}",
                    bookingId, ctx.refund.id, e.message
                )
                return
            }

            // TX2: mark refund SUCCEEDED
            txNew.execute {
                ctx.refund.providerRefundId = refundResp.refundId
                ctx.refund.status = "SUCCEEDED"
                ctx.refund.updatedAt = Instant.now()
                refundRepository.save(ctx.refund)
            }
        } else {
            // No externalId (STUB mode) → mark SUCCEEDED directly
            txNew.execute {
                ctx.refund.status = "SUCCEEDED"
                ctx.refund.updatedAt = Instant.now()
                refundRepository.save(ctx.refund)
            }
        }
        log.info("Deposit refunded for booking {}", bookingId)
    }

    // keepDeposit: deposit stays with master on late cancel / no-show — no action needed at provider

    fun initiateTip(booking: Booking, amountKopecks: Int, tipOptions: TipOptions = TipOptions.NONE): InitiateDepositResult {
        // Check existing tip for this booking
        val existingTip = paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.TIP)
        if (existingTip != null) {
            when (existingTip.status) {
                PaymentStatus.CAPTURED -> throw BusinessRuleException("Чаевые уже отправлены")
                PaymentStatus.PENDING, PaymentStatus.CREATING -> {
                    log.info("Tip already exists for booking {} (paymentId={}), returning idempotent result", booking.id, existingTip.id)
                    return InitiateDepositResult(existingTip.id!!, existingTip.confirmationUrl)
                }
                else -> {
                    // FAILED/CANCELED — delete old record, proceed with new creation
                    paymentRepository.delete(existingTip)
                    paymentRepository.flush()
                }
            }
        }

        val idempotencyKey = UUID.randomUUID()
        val provider = runCatching { PaymentProvider.valueOf(providerName) }.getOrDefault(PaymentProvider.STUB)
        val merchantCustomerId = booking.client.id.toString()

        // Resolve tip flow (same logic as deposit but simpler)
        val tipFlow = resolveTipFlow(tipOptions)
        val savedMethod = when (tipFlow) {
            is DepositFlow.AutopaySavedMethod -> tipFlow.method
            is DepositFlow.ReconfirmationRequired -> tipFlow.method
            else -> null
        }

        val payment = try {
            tx.execute {
                paymentRepository.save(
                    Payment(
                        booking = booking,
                        amountKopecks = amountKopecks,
                        role = PaymentRole.TIP,
                        status = PaymentStatus.CREATING,
                        provider = provider,
                        idempotencyKey = idempotencyKey,
                        platformFeePercentSnapshot = booking.master.platformFeePercent,
                        savedPaymentMethod = savedMethod,
                        deviceId = tipOptions.deviceId,
                    )
                )
            }!!
        } catch (e: DataIntegrityViolationException) {
            log.info("Concurrent tip initiation for booking {}, returning existing payment", booking.id)
            val existing = paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.TIP) ?: throw e
            return InitiateDepositResult(existing.id!!, existing.confirmationUrl)
        }

        val resp = try {
            when (tipFlow) {
                is DepositFlow.AutopaySavedMethod -> {
                    auditService.log("AUTOPAY_ATTEMPTED", tipOptions.userId, "PAYMENT", payment.id.toString())
                    providerPort.createPayment(
                        CreatePaymentRequest(
                            idempotencyKey = idempotencyKey,
                            amountKopecks = amountKopecks,
                            description = "Чаевые: ${booking.service.name} — ${booking.master.displayName}",
                            returnUrl = resolveReturnUrl(),
                            metadata = mapOf("booking_id" to booking.id.toString(), "payment_role" to "TIP"),
                            paymentMethodId = tipFlow.method.providerPaymentMethodId,
                            merchantCustomerId = merchantCustomerId,
                        )
                    )
                }
                else -> {
                    providerPort.createPayment(
                        CreatePaymentRequest(
                            idempotencyKey = idempotencyKey,
                            amountKopecks = amountKopecks,
                            description = "Чаевые: ${booking.service.name} — ${booking.master.displayName}",
                            returnUrl = resolveReturnUrl(),
                            metadata = mapOf("booking_id" to booking.id.toString(), "payment_role" to "TIP"),
                            merchantCustomerId = merchantCustomerId,
                        )
                    )
                }
            }
        } catch (e: Exception) {
            log.error("Provider call failed for tip payment {}, booking {}: {}", payment.id, booking.id, e.message)
            throw e
        }

        val status = if (resp.status == ProviderPaymentStatus.SUCCEEDED) PaymentStatus.CAPTURED else PaymentStatus.PENDING
        val safeConfirmationUrl = validateConfirmationUrl(resp.confirmationUrl)
        val isAutopay = tipFlow is DepositFlow.AutopaySavedMethod && status == PaymentStatus.CAPTURED

        tx.execute {
            payment.externalId = resp.externalId
            payment.confirmationUrl = safeConfirmationUrl
            payment.status = status
            payment.updatedAt = Instant.now()
            if (status == PaymentStatus.CAPTURED) {
                calculateAndSaveFee(payment)
                outboxService.publish(
                    DomainEvent.TipReceived(
                        aggregateId = payment.id!!,
                        data = TipEventData(
                            tipPaymentId = payment.id!!,
                            bookingId = booking.id!!,
                            masterId = booking.master.id!!,
                            masterChatId = booking.master.user.telegramMasterChatId,
                            clientName = booking.client.name,
                            amountRubles = amountKopecks / 100,
                            serviceName = booking.service.name,
                        ),
                    )
                )
            }
            paymentRepository.save(payment)
        }

        if (isAutopay) {
            auditService.log("AUTOPAY_SUCCEEDED", tipOptions.userId, "PAYMENT", payment.id.toString())
            savedPaymentMethodService.markUsed(savedMethod!!.id!!)
            if (tipOptions.deviceId != null && tipOptions.userId != null) {
                deviceTrustService.renewTrust(tipOptions.userId, tipOptions.deviceId)
            }
        }

        return InitiateDepositResult(
            paymentId = payment.id!!,
            confirmationUrl = safeConfirmationUrl,
            autopayCompleted = isAutopay,
        )
    }

    private fun resolveTipFlow(options: TipOptions): DepositFlow {
        if (options.savedPaymentMethodId != null && options.userId != null) {
            val method = savedPaymentMethodService.getActiveForUser(options.userId, options.savedPaymentMethodId)
            if (autopayProperties.enabled &&
                options.deviceId != null &&
                deviceTrustService.isTrustedForSavedPayments(options.userId, options.deviceId, options.clientIp, options.userAgent)
            ) {
                return DepositFlow.AutopaySavedMethod(method)
            }
            return DepositFlow.ReconfirmationRequired(method)
        }
        return DepositFlow.RedirectPlain
    }

    fun findByBookingId(bookingId: UUID): Payment? =
        paymentRepository.findByBookingId(bookingId)

    fun findDepositsByBookingIds(bookingIds: List<UUID>): Map<UUID, Payment> =
        paymentRepository.findByBookingIdInAndRole(bookingIds, PaymentRole.DEPOSIT)
            .associateBy { it.booking.id!! }

    fun findTipByBookingId(bookingId: UUID): Payment? =
        paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)

    fun findTipsByBookingIds(bookingIds: List<UUID>): Map<UUID, Payment> =
        if (bookingIds.isEmpty()) emptyMap()
        else paymentRepository.findByBookingIdInAndRole(bookingIds, PaymentRole.TIP)
            .associateBy { it.booking.id!! }

    fun findBookingIdsWithCapturedTip(bookingIds: List<UUID>): Set<UUID> =
        if (bookingIds.isEmpty()) emptySet()
        else paymentRepository.findBookingIdsWithCapturedTip(bookingIds)

    fun getEarnings(masterId: UUID, from: Instant, to: Instant): EarningsDto {
        val payments = paymentRepository.findDepositsByMasterAndPeriod(masterId, from, to)
        val totalKopecks = payments.sumOf { (it.capturedAmountKopecks ?: it.amountKopecks).toLong() }
        val feeKopecks = payments.sumOf { it.platformFeeKopecks.toLong() }
        val payoutKopecks = payments.sumOf { it.masterPayoutKopecks.toLong() }
        val bookingsCount = payments.map { it.booking.id }.distinct().size
        return EarningsDto(
            totalKopecks = totalKopecks,
            total = totalKopecks / 100,
            platformFeeKopecks = feeKopecks,
            platformFee = feeKopecks / 100,
            payoutKopecks = payoutKopecks,
            payout = payoutKopecks / 100,
            bookingsCount = bookingsCount,
            avgCheckRubles = if (bookingsCount > 0) totalKopecks / 100 / bookingsCount else 0,
        )
    }

    fun getDailyRevenue(masterId: UUID, from: Instant, to: Instant, timezone: String): List<RevenueByDayDto> {
        val sparse = paymentRepository.findDailyRevenue(masterId, from, to, timezone)
        val sparseMap = sparse.associate {
            it.getDay().toLocalDate() to RevenueByDayDto(it.getDay().toLocalDate(), it.getTotalRubles(), it.getPaidBookingsCount())
        }
        val zone = ZoneId.of(timezone)
        val fromDate = from.atZone(zone).toLocalDate()
        val toDate = to.atZone(zone).toLocalDate()
        return generateSequence(fromDate) { it.plusDays(1) }
            .takeWhile { it < toDate }
            .map { sparseMap[it] ?: RevenueByDayDto(it, 0, 0) }
            .toList()
    }

    // --- Two-stage payment operations ---

    fun capturePayment(bookingId: UUID, amountKopecks: Int? = null) {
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
        try {
            val result = providerPort.capturePayment(externalId, amountKopecks, payment.captureIdempotencyKey.toString())
            txNew.execute {
                payment.status = PaymentStatus.CAPTURED
                payment.capturedAmountKopecks = amountKopecks ?: payment.amountKopecks
                payment.capturedAt = Instant.now()
                payment.holdExpiresAt = null
                payment.updatedAt = Instant.now()
                calculateAndSaveFee(payment)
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
                payment.updatedAt = Instant.now()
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

    fun partialCapture(bookingId: UUID, amountKopecks: Int) {
        val payment = txNew.execute {
            val p = paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT) ?: return@execute null
            if (p.status == PaymentStatus.CAPTURED) return@execute null
            if (p.status != PaymentStatus.AUTHORIZED)
                throw BusinessRuleException("Невозможно частично подтвердить платёж со статусом ${p.status}")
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
        try {
            providerPort.capturePayment(partialCaptureExternalId, amountKopecks, payment.captureIdempotencyKey.toString())
            txNew.execute {
                payment.status = PaymentStatus.CAPTURED
                payment.capturedAmountKopecks = amountKopecks
                payment.capturedAt = Instant.now()
                payment.holdExpiresAt = null
                payment.updatedAt = Instant.now()
                // Fee is calculated on the actually captured (partial) amount
                calculateAndSaveFeeForAmount(payment, amountKopecks)
                paymentRepository.save(payment)
            }
            meterRegistry.counter("payments.partial_captured").increment()
            auditService.log("PAYMENT_PARTIAL_CAPTURED", null, "PAYMENT", payment.id.toString())
            log.info("Payment {} partially captured (amount={})", payment.id, amountKopecks)
        } catch (e: Exception) {
            recoverFromCaptureFailure(payment, e)
        }
    }

    fun refundPayment(bookingId: UUID, amountKopecks: Int) {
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
                    status = "PENDING",
                )
            )
            payment.status = PaymentStatus.REFUNDED
            payment.updatedAt = Instant.now()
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
                    )
                )
            } catch (e: Exception) {
                txNew.execute {
                    ctx.refund.status = "FAILED"
                    ctx.refund.updatedAt = Instant.now()
                    refundRepository.save(ctx.refund)
                }
                log.error("Provider refund call failed for booking {}: {}", bookingId, e.message)
                return
            }

            txNew.execute {
                ctx.refund.providerRefundId = refundResp.refundId
                ctx.refund.status = "SUCCEEDED"
                ctx.refund.updatedAt = Instant.now()
                refundRepository.save(ctx.refund)
            }
        } else {
            txNew.execute {
                ctx.refund.status = "SUCCEEDED"
                ctx.refund.updatedAt = Instant.now()
                refundRepository.save(ctx.refund)
            }
        }

        val refundType = if (amountKopecks < ctx.payment.amountKopecks) "partial" else "full"
        meterRegistry.counter("payments.refunded", "type", refundType).increment()
        auditService.log("PAYMENT_REFUND_$refundType".uppercase(), null, "PAYMENT", ctx.payment.id.toString())
        log.info("Payment {} refunded {} kopecks ({})", ctx.payment.id, amountKopecks, refundType)
    }

    private fun recoverFromCaptureFailure(payment: Payment, cause: Exception) {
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
                        payment.status = PaymentStatus.CAPTURED
                        payment.capturedAmountKopecks = payment.capturedAmountKopecks ?: payment.amountKopecks
                        payment.capturedAt = payment.capturedAt ?: Instant.now()
                        payment.holdExpiresAt = null
                        payment.updatedAt = Instant.now()
                        calculateAndSaveFee(payment)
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
                        payment.updatedAt = Instant.now()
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
                PaymentMode.DEPOSIT_PLUS_CASH -> PaymentAction.NoAction  // deposit retained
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
            PaymentMode.DEPOSIT_PLUS_CASH -> PaymentAction.NoAction  // deposit retained
        }
    }

    fun executePaymentAction(bookingId: UUID, action: PaymentAction) {
        when (action) {
            is PaymentAction.CaptureFull -> capturePayment(bookingId)
            is PaymentAction.CaptureDeposit -> partialCapture(bookingId, action.amountKopecks)
            is PaymentAction.VoidAuth -> voidPayment(bookingId)
            is PaymentAction.RefundFull -> refundPayment(bookingId, action.amountKopecks)
            is PaymentAction.RefundPartial -> refundPayment(bookingId, action.refundKopecks)
            PaymentAction.NoAction -> {}
        }
    }

    fun findDepositForUpdate(bookingId: UUID): Payment? =
        paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)

    /**
     * Validates that a confirmationUrl from the payment provider is HTTPS and belongs to an
     * allowed payment provider domain. Returns null for any URL that fails validation so that a
     * misconfigured or compromised provider response cannot store a redirect to an arbitrary host.
     */
    private fun validateConfirmationUrl(url: String?): String? {
        if (url == null) return null
        return try {
            val uri = URI(url)
            if (uri.scheme != "https") {
                log.warn("[payment] rejected confirmationUrl with non-https scheme: {}", uri.scheme)
                return null
            }
            val host = uri.host ?: return null
            val allowedHosts = tBankProperties.allowedPaymentHosts.map { it.lowercase() }.toSet()
            val allowed = allowedHosts.any { h -> host.lowercase() == h || host.lowercase().endsWith(".$h") }
            if (!allowed) {
                log.warn("[payment] rejected confirmationUrl from disallowed host: {}", host)
                null
            } else {
                url
            }
        } catch (e: Exception) {
            log.warn("[payment] rejected malformed confirmationUrl: {}", e.message)
            null
        }
    }

    private fun calculateAndSaveFee(payment: Payment) {
        calculateAndSaveFeeForAmount(payment, payment.amountKopecks)
    }

    /**
     * PROMO BOOKING FEE LOGIC
     *
     * Master payout = servicePrice - fee(servicePrice)  [always full price]
     * Payment amount = servicePrice - discount           [discounted charge]
     * Platform fee = paymentAmount - masterPayout         [CAN BE NEGATIVE = subsidy]
     *
     * Example: service 2000₽, promo 400₽, commission 10%
     *   Charged: 1600₽, Master: 1800₽, Platform: -200₽ (subsidy)
     *
     * DOWNSTREAM IMPACT (negative platformFeeKopecks):
     * - PayoutService: copies platformFeeKopecks → payout shows negative fee (correct: subsidy)
     * - PayoutDto/EarningsDto: display negative fee (admin sees platform subsidy)
     * - PaymentDto: shows negative platformFeeKopecks
     * - Analytics: SUM(platformFeeKopecks) includes negative → reduces total revenue (correct)
     * All downstream code uses masterPayoutKopecks (always positive) for actual payouts.
     * No code assumes platformFeeKopecks >= 0.
     */
    private fun calculateAndSaveFeeForAmount(payment: Payment, amountKopecks: Int) {
        // Use snapshot captured at booking time — not current master profile value
        val feePercent = payment.platformFeePercentSnapshot
        require(feePercent >= BigDecimal.ZERO && feePercent <= BigDecimal(100)) {
            "platformFeePercentSnapshot out of range: $feePercent"
        }

        val booking = payment.booking
        val hasPromoDiscount = booking.discountAmountKopecks > 0

        if (hasPromoDiscount) {
            // Master always gets payout based on full service price (undiscounted)
            val fullServicePrice = booking.servicePriceSnapshotKopecks
            val masterFee = BigDecimal(fullServicePrice)
                .multiply(feePercent)
                .divide(BigDecimal(100), 0, RoundingMode.HALF_UP)
                .toInt()
            payment.masterPayoutKopecks = fullServicePrice - masterFee
            // Platform fee = charged amount - master payout (can be negative = subsidy)
            payment.platformFeeKopecks = amountKopecks - payment.masterPayoutKopecks!!
        } else {
            val fee = BigDecimal(amountKopecks)
                .multiply(feePercent)
                .divide(BigDecimal(100), 0, RoundingMode.HALF_UP)
                .toInt()
            payment.platformFeeKopecks = fee
            payment.masterPayoutKopecks = amountKopecks - fee
        }
    }

    /**
     * Expire all PENDING reconfirmation intents whose expiresAt has passed.
     * @return the number of intents expired
     */
    @Transactional
    fun expireReconfirmationIntents(): Int {
        val now = Instant.now()
        val expired = reconfirmationIntentRepository.findExpiredPendingIntents(now)
        if (expired.isEmpty()) return 0
        expired.forEach { intent ->
            intent.status = "EXPIRED"
            intent.updatedAt = Instant.now()
            reconfirmationIntentRepository.save(intent)
            meterRegistry.counter("reconfirmation_intents.expired").increment()
        }
        return expired.size
    }
}
