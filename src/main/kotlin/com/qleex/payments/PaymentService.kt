package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.payments.dto.EarningsDto
import com.qleex.payments.dto.PaymentDto
import com.qleex.payments.dto.TipEventData
import com.qleex.payments.entity.Payment
import com.qleex.payments.entity.Refund
import com.qleex.payments.enums.PaymentProvider
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.CreatePaymentRequest
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.provider.RefundRequest
import com.qleex.payments.provider.YooKassaProperties
import com.qleex.payments.repository.PaymentRepository
import com.qleex.payments.repository.RefundRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URI
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

private val ALLOWED_PAYMENT_HOSTS = setOf("yookassa.ru", "yoomoney.ru")

data class InitiateDepositResult(
    val paymentId: UUID,
    val confirmationUrl: String?,
)

@Service
class PaymentService(
    private val paymentRepository: PaymentRepository,
    private val refundRepository: RefundRepository,
    private val providerPort: PaymentProviderPort,
    private val yookassaProperties: YooKassaProperties,
    private val appUrlProperties: AppUrlProperties,
    private val outboxService: OutboxService,
    @Value("\${app.payments.deposit-percent:20}") private val depositPercent: Int,
    @Value("\${app.payments.provider:STUB}") private val providerName: String,
    transactionManager: PlatformTransactionManager,
) {
    companion object {
        const val PAYMENT_RETURN_PATH = "/bookings/payment-return"
    }
    init {
        require(depositPercent in 1..100) {
            "app.payments.deposit-percent must be between 1 and 100, got: $depositPercent"
        }
    }

    private val log = LoggerFactory.getLogger(javaClass)

    private fun resolveReturnUrl(): String =
        yookassaProperties.returnUrl.ifBlank {
            appUrlProperties.clientUrl(PAYMENT_RETURN_PATH)
        }

    private val tx = TransactionTemplate(transactionManager)
    private val txNew = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    fun initiateDeposit(booking: Booking): InitiateDepositResult {
        // Idempotency: if a payment already exists for this booking+role, return it
        paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.DEPOSIT)?.let { existing ->
            log.info("Payment already exists for booking {} (paymentId={}), returning idempotent result", booking.id, existing.id)
            return InitiateDepositResult(existing.id!!, existing.confirmationUrl)
        }

        // Deposit is a fixed percentage of service price, configurable via app.payments.deposit-percent.
        // Full service price is settled offline between client and master after the appointment.
        val depositKopecks = (booking.service.priceKopecks * depositPercent / 100.0).roundToInt()
        val idempotencyKey = UUID.randomUUID()
        val provider = runCatching { PaymentProvider.valueOf(providerName) }.getOrDefault(PaymentProvider.STUB)

        // 3-phase deposit: (1) persist CREATING → commit, (2) call provider outside TX,
        // (3) update with result → commit. If phase 2 fails, CreatePaymentRetryScheduler
        // retries using the stored idempotencyKey (YooKassa guarantees 24h idempotency).
        // Phase 1: Persist CREATING state and commit — if provider call fails, retry scheduler will pick this up
        val payment = try {
            tx.execute {
                paymentRepository.save(
                    Payment(
                        booking = booking,
                        amountKopecks = depositKopecks,
                        role = PaymentRole.DEPOSIT,
                        status = PaymentStatus.CREATING,
                        provider = provider,
                        idempotencyKey = idempotencyKey,
                        // Snapshot fee % at creation time — immune to later admin changes
                        platformFeePercentSnapshot = booking.master.platformFeePercent,
                    )
                )
            }!!
        } catch (e: DataIntegrityViolationException) {
            // Concurrent request already inserted a payment for this booking+role — return it idempotently
            log.info("Concurrent deposit initiation for booking {}, returning existing payment", booking.id)
            val existing = paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.DEPOSIT) ?: throw e
            return InitiateDepositResult(existing.id!!, existing.confirmationUrl)
        }

        // Phase 2: Call external provider — outside transaction boundary
        val resp = try {
            providerPort.createPayment(
                CreatePaymentRequest(
                    idempotencyKey = idempotencyKey,
                    amountKopecks = depositKopecks,
                    description = "Депозит: ${booking.service.name} — ${booking.master.displayName}",
                    returnUrl = resolveReturnUrl(),
                    metadata = mapOf(
                        "booking_id" to booking.id.toString(),
                        "payment_role" to "DEPOSIT",
                    ),
                )
            )
        } catch (e: Exception) {
            // CREATING record stays in DB — retry scheduler will handle it
            log.error("Provider call failed for payment {}, booking {}: {}", payment.id, booking.id, e.message)
            throw e
        }

        // Phase 3: Update payment with provider result
        val status = if (resp.status == ProviderPaymentStatus.SUCCEEDED) PaymentStatus.CAPTURED else PaymentStatus.PENDING
        val safeConfirmationUrl = validateConfirmationUrl(resp.confirmationUrl)
        tx.execute {
            payment.externalId = resp.externalId
            payment.confirmationUrl = safeConfirmationUrl
            payment.status = status
            payment.updatedAt = Instant.now()
            if (status == PaymentStatus.CAPTURED) calculateAndSaveFee(payment)
            paymentRepository.save(payment)
        }

        return InitiateDepositResult(payment.id!!, safeConfirmationUrl)
    }

    /**
     * Called by [CreatePaymentRetryScheduler] when a CREATING payment's idempotencyKey has expired
     * (older than 23h — YooKassa guarantees idempotency for 24h only).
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
                returnUrl = yookassaProperties.returnUrl,
                metadata = mapOf(
                    "booking_id" to payment.booking.id.toString(),
                    "payment_role" to payment.role.name,
                ),
            )
        )

        val status = if (resp.status == ProviderPaymentStatus.SUCCEEDED) PaymentStatus.CAPTURED else PaymentStatus.PENDING
        payment.externalId = resp.externalId
        payment.confirmationUrl = validateConfirmationUrl(resp.confirmationUrl)
        payment.status = status
        payment.updatedAt = Instant.now()
        if (status == PaymentStatus.CAPTURED) calculateAndSaveFee(payment)
        paymentRepository.save(payment)

        log.info("CREATING payment {} retried successfully → {} (externalId={})", payment.id, status, resp.externalId)
    }

    @Transactional
    fun markDepositCaptured(externalId: String) {
        val payment = paymentRepository.findByExternalId(externalId) ?: return
        if (payment.status == PaymentStatus.CAPTURED) return  // idempotent
        payment.status = PaymentStatus.CAPTURED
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
            val existingRefundTotal = refundRepository.sumSucceededAmountKopecksByPaymentId(payment.id!!)
            if (existingRefundTotal >= payment.amountKopecks) {
                log.warn(
                    "Refund already fully processed for payment {} (existing={} kopecks, payment={} kopecks), skipping",
                    payment.id, existingRefundTotal, payment.amountKopecks
                )
                return@execute null
            }

            val idempotencyKey = UUID.randomUUID()
            val refund = refundRepository.save(
                Refund(
                    payment = payment,
                    amountKopecks = payment.amountKopecks,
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
            val refundResp = try {
                providerPort.refundPayment(
                    RefundRequest(
                        idempotencyKey = ctx.refund.idempotencyKey,
                        externalId = ctx.payment.externalId!!,
                        amountKopecks = ctx.payment.amountKopecks,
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

    // keepDeposit: deposit stays with master on late cancel / no-show — no action needed in YooKassa

    fun initiateTip(booking: Booking, amountKopecks: Int): InitiateDepositResult {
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

        // 3-phase tip: same pattern as initiateDeposit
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
                    )
                )
            }!!
        } catch (e: DataIntegrityViolationException) {
            log.info("Concurrent tip initiation for booking {}, returning existing payment", booking.id)
            val existing = paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.TIP) ?: throw e
            return InitiateDepositResult(existing.id!!, existing.confirmationUrl)
        }

        val resp = try {
            providerPort.createPayment(
                CreatePaymentRequest(
                    idempotencyKey = idempotencyKey,
                    amountKopecks = amountKopecks,
                    description = "Чаевые: ${booking.service.name} — ${booking.master.displayName}",
                    returnUrl = resolveReturnUrl(),
                    metadata = mapOf(
                        "booking_id" to booking.id.toString(),
                        "payment_role" to "TIP",
                    ),
                )
            )
        } catch (e: Exception) {
            log.error("Provider call failed for tip payment {}, booking {}: {}", payment.id, booking.id, e.message)
            throw e
        }

        val status = if (resp.status == ProviderPaymentStatus.SUCCEEDED) PaymentStatus.CAPTURED else PaymentStatus.PENDING
        val safeConfirmationUrl = validateConfirmationUrl(resp.confirmationUrl)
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

        return InitiateDepositResult(payment.id!!, safeConfirmationUrl)
    }

    fun findByBookingId(bookingId: UUID): Payment? =
        paymentRepository.findByBookingId(bookingId)

    fun findDepositsByBookingIds(bookingIds: List<UUID>): Map<UUID, Payment> =
        paymentRepository.findByBookingIdInAndRole(bookingIds, PaymentRole.DEPOSIT)
            .associateBy { it.booking.id!! }

    fun findTipByBookingId(bookingId: UUID): Payment? =
        paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)

    fun findBookingIdsWithCapturedTip(bookingIds: List<UUID>): Set<UUID> =
        if (bookingIds.isEmpty()) emptySet()
        else paymentRepository.findBookingIdsWithCapturedTip(bookingIds)

    fun getEarnings(masterId: UUID, from: Instant, to: Instant): EarningsDto {
        val payments = paymentRepository.findByMasterIdAndStatusAndPeriod(
            masterId, PaymentStatus.CAPTURED, from, to,
        )
        val totalKopecks = payments.sumOf { it.amountKopecks.toLong() }
        val feeKopecks = payments.sumOf { it.platformFeeKopecks.toLong() }
        val payoutKopecks = payments.sumOf { it.masterPayoutKopecks.toLong() }
        return EarningsDto(
            totalKopecks = totalKopecks,
            total = totalKopecks / 100,
            platformFeeKopecks = feeKopecks,
            platformFee = feeKopecks / 100,
            payoutKopecks = payoutKopecks,
            payout = payoutKopecks / 100,
            bookingsCount = payments.size,
        )
    }

    /**
     * Validates that a confirmationUrl from the payment provider is HTTPS and belongs to an
     * allowed YooKassa domain. Returns null for any URL that fails validation so that a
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
            val allowed = ALLOWED_PAYMENT_HOSTS.any { h -> host == h || host.endsWith(".$h") }
            if (!allowed) {
                log.warn("[payment] rejected confirmationUrl from disallowed host: {}", host)
                null
            } else url
        } catch (e: Exception) {
            log.warn("[payment] rejected malformed confirmationUrl: {}", e.message)
            null
        }
    }

    private fun calculateAndSaveFee(payment: Payment) {
        // Use snapshot captured at booking time — not current master profile value
        val feePercent = payment.platformFeePercentSnapshot
        require(feePercent >= BigDecimal.ZERO && feePercent <= BigDecimal(100)) {
            "platformFeePercentSnapshot out of range: $feePercent"
        }
        val fee = BigDecimal(payment.amountKopecks)
            .multiply(feePercent)
            .divide(BigDecimal(100), 0, RoundingMode.HALF_UP)
            .toInt()
        payment.platformFeeKopecks = fee
        payment.masterPayoutKopecks = payment.amountKopecks - fee
    }
}
