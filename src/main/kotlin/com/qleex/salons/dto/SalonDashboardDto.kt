package com.qleex.salons.dto

import com.qleex.analytics.PeriodScopedAnalytics
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.TimelinePoint

data class SalonDashboardDto(
    override val meta: AnalyticsResponseMeta,
    val activeMasterCount: Int,
    val totalBookings: Long,
    val completedBookings: Long,
    val completionRate: Double?,
    val noShowCount: Long,
    val deltaBookingsPercent: Double?,
    val deltaGmvPercent: Double?,
    val gmvKopecks: Long,
    val platformFeeKopecks: Long,
    val uniqueClients: Long,
    val avgRating: Double?,
    val reviewCount: Long,
    val bookingTimeline: List<TimelinePoint>,
    val revenueTimeline: List<TimelinePoint>,
    val masters: List<SalonMasterStatsRow>,
) : PeriodScopedAnalytics
