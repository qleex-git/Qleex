package com.qleex.payments.payout.dto

import com.qleex.payments.payout.enums.PayoutFlowType
import com.qleex.payments.payout.enums.PayoutStatus
import java.time.Instant
import java.util.UUID

data class PayoutDto(
    val id: UUID,
    val paymentId: UUID,
    val grossAmountKopecks: Int,
    val grossAmount: Int,
    val platformFeeKopecks: Int,
    val platformFee: Int,
    val netAmountKopecks: Int,
    val netAmount: Int,
    val status: PayoutStatus,
    val flowType: PayoutFlowType,
    val availableAt: Instant,
    val scheduledAt: Instant?,
    val processedAt: Instant?,
    val attemptNo: Int,
    val errorMessage: String?,
    val createdAt: Instant,
)
