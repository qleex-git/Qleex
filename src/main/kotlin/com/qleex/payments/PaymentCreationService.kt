package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.payments.dto.TipEventData
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.CaptureMode
import com.qleex.payments.enums.PaymentMode
import com.qleex.payments.enums.PaymentProvider
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.CreatePaymentRequest
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.provider.TBankProperties
import com.qleex.payments.repository.PaymentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToLong

/**
 * Payment initiation: deposit and tip creation, idempotent provider calls, retry/expiry.
 *
 * **Owns**: Creating DEPOSIT and TIP payments, provider-call idempotency, CREATING→PENDING/AUTHORIZED/CAPTURED transitions.
 *
 * **Never**: Capture/void/refund, booking state transitions, payment reads.
 */
@Service
class PaymentCreationService(
    private val paymentRepository: PaymentRepository,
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
    private val receiptBuilder: PaymentReceiptBuilder,
    private val clock: Clock,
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

    fun initiateDeposit(booking: Booking, options: DepositOptions = DepositOptions.NONE): InitiateDepositResult {
        // Idempotency: if a payment already exists for this booking+role, return it
        paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.DEPOSIT)?.let { existing ->
            log.info("Payment already exists for booking {} (paymentId={}), returning idempotent result", booking.id, existing.id)
            return InitiateDepositResult(existing.id!!, existing.confirmationUrl)
        }

        // Calculate payment amount from booking snapshots. Discount is applied uniformly so the
        // deposit portion stored on the Payment row reflects the actual paid total. Otherwise
        // the partial-refund flow (PaymentService: refundAmount = amountKopecks - depositAmountKopecks)
        // under-refunds discounted bookings. Note: promo codes are blocked for DEPOSIT_PLUS_CASH at
        // booking time, so discountAmountKopecks is 0 in that branch — using effectivePrice is safe.
        val effectivePrice = (booking.servicePriceSnapshotKopecks - booking.discountAmountKopecks).toLong()
        val paymentAmountKopecks: Long = when (booking.paymentMode) {
            PaymentMode.FULL_CARD -> effectivePrice
            PaymentMode.DEPOSIT_PLUS_CASH -> (effectivePrice * booking.depositPercentSnapshot / 100.0).roundToLong()
        }
        val depositAmountKopecks: Long = (effectivePrice * booking.depositPercentSnapshot / 100.0).roundToLong()

        // Determine capture mode based on time until booking
        val daysUntilBooking = Duration.between(Instant.now(clock), booking.startsAt).toDays()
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
                        platformFeePercentSnapshot = booking.master.effectivePlatformFeePercent(clock.instant()),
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
                            receipt = receiptBuilder.buildForCreate(booking, paymentAmountKopecks, PaymentRole.DEPOSIT),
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
                            receipt = receiptBuilder.buildForCreate(booking, paymentAmountKopecks, PaymentRole.DEPOSIT),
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
                            receipt = receiptBuilder.buildForCreate(booking, paymentAmountKopecks, PaymentRole.DEPOSIT),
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
                            receipt = receiptBuilder.buildForCreate(booking, paymentAmountKopecks, PaymentRole.DEPOSIT),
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
                        expiresAt = Instant.now(clock).plus(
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
            payment.updatedAt = Instant.now(clock)
            if (reconfirmationIntentId != null) {
                payment.reconfirmationIntent = reconfirmationIntentRepository.findById(reconfirmationIntentId).orElse(null)
            }
            if (status == PaymentStatus.CAPTURED) PaymentFeeCalculator.calculateAndSaveFee(payment)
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
        payment.updatedAt = Instant.now(clock)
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
                receipt = receiptBuilder.buildForCreate(payment.booking, payment.amountKopecks, payment.role),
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
        payment.updatedAt = Instant.now(clock)
        if (status == PaymentStatus.CAPTURED) PaymentFeeCalculator.calculateAndSaveFee(payment)
        paymentRepository.save(payment)

        log.info("CREATING payment {} retried successfully → {} (externalId={})", payment.id, status, resp.externalId)
    }

    fun initiateTip(booking: Booking, amountKopecks: Long, tipOptions: TipOptions = TipOptions.NONE): InitiateDepositResult {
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
                        platformFeePercentSnapshot = booking.master.effectivePlatformFeePercent(clock.instant()),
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
                            receipt = receiptBuilder.buildForCreate(booking, amountKopecks, PaymentRole.TIP),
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
                            receipt = receiptBuilder.buildForCreate(booking, amountKopecks, PaymentRole.TIP),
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
            payment.updatedAt = Instant.now(clock)
            if (status == PaymentStatus.CAPTURED) {
                PaymentFeeCalculator.calculateAndSaveFee(payment)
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

    /**
     * Validates that a confirmationUrl from the payment provider is HTTPS and belongs to an
     * allowed payment provider domain. Returns null for any URL that fails validation so that a
     * misconfigured or compromised provider response cannot store a redirect to an arbitrary host.
     */
    internal fun validateConfirmationUrl(url: String?): String? {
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
}
