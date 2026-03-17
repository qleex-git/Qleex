package com.qleex.payments.payout.dto

import java.time.Instant

data class PayoutSummaryDto(
    val pendingAmountKopecks: Long,
    val pendingAmount: Long,
    val paidAmountKopecks: Long,
    val paidAmount: Long,
    val lastPayoutAt: Instant?,
    val nextEligibleAt: Instant?,
)
