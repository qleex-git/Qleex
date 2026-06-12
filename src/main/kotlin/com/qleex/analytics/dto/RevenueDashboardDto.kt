package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics
import java.time.LocalDate
import java.util.UUID

// DESIGN (do NOT "fix" in review — see memory analytics-design-decisions):
// booking-side (masterRevenueGross/netBooked) and payment-side (gmv/fees/refunds/net) are
// SEPARATE labelled families, shown side-by-side, NEVER summed/subtracted across families.
// netBooked = gross − discount − giftCard (booking-side); it deliberately does NOT subtract
// refunds (a payment concept). A booking with a captured payment appears in BOTH families.
data class RevenueDashboardDto(
    override val meta: AnalyticsResponseMeta,
    // Payment-settlement (GMV) — "по платежам". Real 0 offline (no captured payments).
    val gmvKopecks: Long,
    val platformFeesKopecks: Long,
    val refundsKopecks: Long,
    val netRevenueKopecks: Long,
    val transactionCount: Long,
    val avgTransactionKopecks: Long,
    val deltaGmv: Double?,
    // Booking-derived realized revenue — "по броням". Always populated, real numbers offline.
    val masterRevenueGrossKopecks: Long,
    val discountsKopecks: Long,
    val giftCardsKopecks: Long,
    val netBookedKopecks: Long,
    val platformCommissionKopecks: Long,
    val masterNetKopecks: Long,
    val bookedPipelineKopecks: Long,
    val noShowLostGrossKopecks: Long,
    val noShowCount: Long,
    // Payout settlement — the only source of paid/unpaid. Real 0 offline (no payout rows).
    val masterPaidOutKopecks: Long,
    val masterPendingPayoutKopecks: Long,
    val deltaMasterRevenueGross: Double?,
    val revenueTimeline: List<RevenueTimelinePoint>,
    val paymentMethodBreakdown: List<PaymentMethodBreakdown>,
    val topMastersByRevenue: List<MasterRevenueDto>,
) : PeriodScopedAnalytics

data class RevenueTimelinePoint(
    val date: LocalDate,
    val gmvKopecks: Long,
    // Booking-derived realized gross for the same UTC day bucket — lines align with gmvKopecks.
    val masterRevenueGrossKopecks: Long = 0L,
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
    // Booking-derived realized gross for this master ("по броням"). Real numbers offline.
    val masterRevenueGrossKopecks: Long = 0L,
)
