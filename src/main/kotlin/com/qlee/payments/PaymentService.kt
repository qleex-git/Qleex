package com.qlee.payments

import com.qlee.bookings.entity.Booking
import com.qlee.payments.dto.EarningsDto
import com.qlee.payments.dto.PaymentDto
import com.qlee.payments.entity.Payment
import com.qlee.payments.entity.Refund
import com.qlee.payments.enums.PaymentProvider
import com.qlee.payments.enums.PaymentRole
import com.qlee.payments.enums.PaymentStatus
import com.qlee.payments.provider.CreatePaymentRequest
import com.qlee.payments.provider.PaymentProviderPort
import com.qlee.payments.provider.ProviderPaymentStatus
import com.qlee.payments.provider.RefundRequest
import com.qlee.payments.provider.YooKassaProperties
import com.qlee.payments.repository.PaymentRepository
import com.qlee.payments.repository.RefundRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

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
    @Value("\${app.payments.deposit-percent:20}") private val depositPercent: Int,
    @Value("\${app.payments.provider:STUB}") private val providerName: String,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val tx = TransactionTemplate(transactionManager)

    fun initiateDeposit(booking: Booking): InitiateDepositResult {
        // Idempotency: if a payment already exists for this booking+role, return it
        paymentRepository.findByBookingIdAndRole(booking.id!!, PaymentRole.DEPOSIT)?.let { existing ->
            log.info("Payment already exists for booking {} (paymentId={}), returning idempotent result", booking.id, existing.id)
            return InitiateDepositResult(existing.id!!, existing.confirmationUrl)
        }

        val depositKopecks = (booking.service.priceKopecks * depositPercent / 100.0).roundToInt()
        val idempotencyKey = UUID.randomUUID()
        val provider = runCatching { PaymentProvider.valueOf(providerName) }.getOrDefault(PaymentProvider.STUB)

        // Phase 1: Persist CREATING state and commit — if provider call fails, retry scheduler will pick this up
        val payment = tx.execute {
            paymentRepository.save(
                Payment(
                    booking = booking,
                    amountKopecks = depositKopecks,
                    role = PaymentRole.DEPOSIT,
                    status = PaymentStatus.CREATING,
                    provider = provider,
                    idempotencyKey = idempotencyKey,
                )
            )
        }!!

        // Phase 2: Call external provider — outside transaction boundary
        val resp = try {
            providerPort.createPayment(
                CreatePaymentRequest(
                    idempotencyKey = idempotencyKey,
                    amountKopecks = depositKopecks,
                    description = "Депозит: ${booking.service.name} — ${booking.master.displayName}",
                    returnUrl = yookassaProperties.returnUrl,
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
        tx.execute {
            payment.externalId = resp.externalId
            payment.confirmationUrl = resp.confirmationUrl
            payment.status = status
            payment.updatedAt = Instant.now()
            if (status == PaymentStatus.CAPTURED) calculateAndSaveFee(payment)
            paymentRepository.save(payment)
        }

        return InitiateDepositResult(payment.id!!, resp.confirmationUrl)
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
        payment.confirmationUrl = resp.confirmationUrl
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
    }

    @Transactional
    fun refundDeposit(bookingId: UUID) {
        val payment = paymentRepository.findByBookingId(bookingId) ?: return
        if (payment.status != PaymentStatus.CAPTURED) return

        // Invariant: prevent over-refund (idempotency guard via sum check)
        val existingRefundTotal = refundRepository.sumAmountKopecksByPaymentId(payment.id!!)
        if (existingRefundTotal >= payment.amountKopecks) {
            log.warn(
                "Refund already fully processed for payment {} (existing={} kopecks, payment={} kopecks), skipping",
                payment.id, existingRefundTotal, payment.amountKopecks
            )
            return
        }

        val idempotencyKey = UUID.randomUUID()
        var providerRefundId: String? = null

        if (payment.externalId != null) {
            val refundResp = providerPort.refundPayment(
                RefundRequest(
                    idempotencyKey = idempotencyKey,
                    externalId = payment.externalId!!,
                    amountKopecks = payment.amountKopecks,
                )
            )
            providerRefundId = refundResp.refundId
        }

        payment.status = PaymentStatus.REFUNDED
        payment.updatedAt = Instant.now()
        paymentRepository.save(payment)

        refundRepository.save(
            Refund(
                payment = payment,
                amountKopecks = payment.amountKopecks,
                providerRefundId = providerRefundId,
                idempotencyKey = idempotencyKey,
                status = "SUCCEEDED",
            )
        )
        log.info("Deposit refunded for booking {}", bookingId)
    }

    // keepDeposit: deposit stays with master on late cancel / no-show — no action needed in YooKassa

    fun findByBookingId(bookingId: UUID): Payment? =
        paymentRepository.findByBookingId(bookingId)

    fun getEarnings(masterId: UUID, from: Instant, to: Instant): EarningsDto {
        val payments = paymentRepository.findByMasterIdAndStatusAndPeriod(
            masterId, PaymentStatus.CAPTURED, from, to,
        )
        val totalKopecks = payments.sumOf { it.amountKopecks }
        val feeKopecks = payments.sumOf { it.platformFeeKopecks }
        val payoutKopecks = payments.sumOf { it.masterPayoutKopecks }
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

    private fun calculateAndSaveFee(payment: Payment) {
        val feePercent = payment.booking.master.platformFeePercent
        val fee = BigDecimal(payment.amountKopecks)
            .multiply(feePercent)
            .divide(BigDecimal(100), 0, RoundingMode.HALF_UP)
            .toInt()
        payment.platformFeeKopecks = fee
        payment.masterPayoutKopecks = payment.amountKopecks - fee
    }
}
