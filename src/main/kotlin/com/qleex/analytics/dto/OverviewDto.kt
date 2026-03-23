package com.qleex.analytics.dto

data class OverviewDto(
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
)
