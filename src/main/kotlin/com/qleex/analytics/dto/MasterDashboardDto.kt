package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class MasterDashboardDto(
    override val meta: AnalyticsResponseMeta,
    val totalBookings: Long,
    val completedBookings: Long,
    val completionRate: Double?,
    val deltaBookings: Double?,
    val deltaCompletionRate: Double?,
    val gmvKopecks: Long,
    val deltaGmvPercent: Double?,
    val uniqueClients: Long,
    val avgRating: Double?,
    val reviewCount: Long,
    val deltaAvgRating: Double?,
    val bookingTimeline: List<TimelinePoint>,
    val revenueTimeline: List<TimelinePoint>,
    val lifetimeRepeatClientRate: Double?,
) : PeriodScopedAnalytics
