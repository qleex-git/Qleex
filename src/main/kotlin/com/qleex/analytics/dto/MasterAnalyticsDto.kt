package com.qleex.analytics.dto

data class MasterAnalyticsDto(
    val totalActive: Long,
    val newInPeriod: Long,
    val avgBookingsPerMaster: Double,
    val topMasters: List<MasterRankingDto>,
)

data class MasterRankingDto(
    val displayName: String,
    val city: String,
    val totalBookings: Long,
    val completedBookings: Long,
    val completionRate: Double,
    val avgResponseMinutes: Double?,
)
