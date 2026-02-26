package com.qlee.payments

import com.qlee.bookings.entity.Booking
import com.qlee.common.exception.BusinessRuleException
import com.qlee.common.exception.NotFoundException
import com.qlee.payments.dto.EarningsDto
import com.qlee.payments.dto.PaymentDto
import com.qlee.payments.entity.Payment
import com.qlee.payments.enums.PaymentStatus
import com.qlee.payments.repository.PaymentRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.util.UUID

@Service
class PaymentService(
    private val paymentRepository: PaymentRepository,
) {

    @Transactional
    fun initiatePayment(booking: Booking): PaymentDto {
        paymentRepository.findByBookingId(booking.id!!)?.let {
            throw BusinessRuleException("Payment already exists for this booking")
        }

        val payment = paymentRepository.save(
            Payment(
                booking = booking,
                amountKopecks = booking.service.priceKopecks,
            )
        )
        return PaymentDto.from(payment)
    }

    @Transactional
    fun capturePayment(paymentId: UUID): PaymentDto {
        val payment = paymentRepository.findById(paymentId)
            .orElseThrow { NotFoundException("Payment not found") }

        if (payment.status != PaymentStatus.PENDING && payment.status != PaymentStatus.AUTHORIZED) {
            throw BusinessRuleException("Cannot capture payment with status ${payment.status}")
        }

        val feePercent = payment.booking.master.platformFeePercent
        val fee = BigDecimal(payment.amountKopecks)
            .multiply(feePercent)
            .divide(BigDecimal(100), 0, RoundingMode.HALF_UP)
            .toInt()

        payment.platformFeeKopecks = fee
        payment.masterPayoutKopecks = payment.amountKopecks - fee
        payment.status = PaymentStatus.CAPTURED
        payment.updatedAt = Instant.now()
        paymentRepository.save(payment)
        return PaymentDto.from(payment)
    }

    @Transactional
    fun refundPayment(paymentId: UUID): PaymentDto {
        val payment = paymentRepository.findById(paymentId)
            .orElseThrow { NotFoundException("Payment not found") }

        if (payment.status != PaymentStatus.AUTHORIZED && payment.status != PaymentStatus.CAPTURED) {
            throw BusinessRuleException("Cannot refund payment with status ${payment.status}")
        }

        payment.status = PaymentStatus.REFUNDED
        payment.updatedAt = Instant.now()
        paymentRepository.save(payment)
        return PaymentDto.from(payment)
    }

    fun findByBookingId(bookingId: UUID): Payment? {
        return paymentRepository.findByBookingId(bookingId)
    }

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
}
