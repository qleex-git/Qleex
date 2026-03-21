package com.qleex.payments.dto

data class EarningsDto(
    val totalKopecks: Long,
    val total: Long,
    val platformFeeKopecks: Long,
    val platformFee: Long,
    val payoutKopecks: Long,
    val payout: Long,
    val bookingsCount: Int,
    val avgCheckRubles: Long,
)
