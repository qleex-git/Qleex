package com.qleex.payments.dto

import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentProvider
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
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
    val role: PaymentRole,
    val provider: PaymentProvider,
    val confirmationUrl: String?,
    val createdAt: Instant,
) {
    companion object {
        fun from(p: Payment, confirmationUrl: String? = null) = PaymentDto(
            id = p.id!!,
            bookingId = p.booking.id!!,
            amountKopecks = p.amountKopecks,
            amount = p.amountKopecks / 100,
            platformFeeKopecks = p.platformFeeKopecks,
            masterPayoutKopecks = p.masterPayoutKopecks,
            status = p.status,
            role = p.role,
            provider = p.provider,
            confirmationUrl = confirmationUrl,
            createdAt = p.createdAt,
        )
    }
}
