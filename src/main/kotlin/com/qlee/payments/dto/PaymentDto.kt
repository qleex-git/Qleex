package com.qlee.payments.dto

import com.qlee.payments.entity.Payment
import com.qlee.payments.enums.PaymentProvider
import com.qlee.payments.enums.PaymentStatus
import java.time.Instant
import java.util.UUID

data class PaymentDto(
    val id: UUID,
    val bookingId: UUID,
    val amountKopecks: Int,
    val amount: Int,
    val platformFeeKopecks: Int,
    val masterPayoutKopecks: Int,
    val status: PaymentStatus,
    val provider: PaymentProvider,
    val createdAt: Instant,
) {
    companion object {
        fun from(p: Payment) = PaymentDto(
            id = p.id!!,
            bookingId = p.booking.id!!,
            amountKopecks = p.amountKopecks,
            amount = p.amountKopecks / 100,
            platformFeeKopecks = p.platformFeeKopecks,
            masterPayoutKopecks = p.masterPayoutKopecks,
            status = p.status,
            provider = p.provider,
            createdAt = p.createdAt,
        )
    }
}
