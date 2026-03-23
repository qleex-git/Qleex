package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class OverviewDto(
    override val meta: AnalyticsResponseMeta,
    val totalUsers: Long,
    val newUsersInPeriod: Long,
    val activeUsersToday: Long,
    val totalBookings: Long,
    val bookingsInPeriod: Long,
    val completionRate: Double?,
    val activeMasters: Long,
    val avgConfirmMinutes: Double?,
    val deltaUsers: Double?,
    val deltaBookings: Double?,
    val deltaCompletionRate: Double?,
    val deltaMasters: Double?,
    val funnelSummary: FunnelDto?,
) : PeriodScopedAnalytics
