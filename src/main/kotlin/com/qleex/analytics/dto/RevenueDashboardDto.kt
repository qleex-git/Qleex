package com.qleex.analytics.dto

import java.time.LocalDate

data class RevenueDashboardDto(
    val gmvKopecks: Long,
    val platformFeesKopecks: Long,
    val refundsKopecks: Long,
    val netRevenueKopecks: Long,
    val transactionCount: Long,
    val avgTransactionKopecks: Long,
    val deltaGmv: Double?,
    val revenueTimeline: List<RevenueTimelinePoint>,
    val paymentMethodBreakdown: List<PaymentMethodBreakdown>,
)

data class RevenueTimelinePoint(
    val date: LocalDate,
    val gmvKopecks: Long,
)

data class PaymentMethodBreakdown(
    val method: String,
    val count: Long,
    val amountKopecks: Long,
)
