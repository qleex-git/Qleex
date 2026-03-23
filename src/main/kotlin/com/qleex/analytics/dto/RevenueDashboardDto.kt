package com.qleex.analytics.dto

import java.time.LocalDate
import java.util.UUID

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
    val topMastersByRevenue: List<MasterRevenueDto>,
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

data class MasterRevenueDto(
    val masterId: UUID,
    val displayName: String,
    val city: String,
    val gmvKopecks: Long,
    val feesKopecks: Long,
    val transactionsCount: Long,
)
