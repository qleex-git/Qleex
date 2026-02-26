package com.qlee.payments.dto

data class EarningsDto(
    val totalKopecks: Int,
    val total: Int,
    val platformFeeKopecks: Int,
    val platformFee: Int,
    val payoutKopecks: Int,
    val payout: Int,
    val bookingsCount: Int,
)
