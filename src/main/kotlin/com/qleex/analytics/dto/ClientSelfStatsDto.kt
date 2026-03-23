package com.qleex.analytics.dto

data class ClientSelfStatsDto(
    val totalBookings: Long,
    val completedBookings: Long,
    val totalSpentKopecks: Long,
    val uniqueMasters: Long,
    val reviewsWritten: Long,
    val favoriteCount: Long,
    val memberSinceDays: Long,
    val topServiceName: String?,
)
