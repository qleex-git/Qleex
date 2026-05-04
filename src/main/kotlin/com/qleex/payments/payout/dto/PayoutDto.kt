package com.qleex.payments.payout.dto

import com.qleex.payments.payout.enums.PayoutFlowType
import com.qleex.payments.payout.enums.PayoutStatus
import java.time.Instant
import java.util.UUID

// F58: ruble fields widened from `Int` to `Long`. Cumulative payout aggregates
// (sumTotalPaidOut etc.) regularly exceed Int.MAX_VALUE = ~21,474,836 RUB for
// high-volume masters; the previous .toInt() conversion silently wrapped to a
// negative number. Money convention is project-wide Long.
data class PayoutDto(
    val id: UUID,
    val paymentId: UUID,
    val grossAmountKopecks: Long,
    val grossAmount: Long,
    val platformFeeKopecks: Long,
    val platformFee: Long,
    val netAmountKopecks: Long,
    val netAmount: Long,
    val status: PayoutStatus,
    val flowType: PayoutFlowType,
    val availableAt: Instant,
    val scheduledAt: Instant?,
    val processedAt: Instant?,
    val attemptNo: Int,
    val errorMessage: String?,
    val createdAt: Instant,
)
