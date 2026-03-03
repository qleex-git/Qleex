package com.qleex.analytics.dto

data class ServiceAnalyticsDto(
    val topServices: List<ServiceRankingDto>,
    val avgPrice: Int,
    val avgDurationMinutes: Int,
)

data class ServiceRankingDto(
    val name: String,
    val totalBookings: Long,
    val completedBookings: Long,
    val avgPrice: Int,
    val avgDurationMinutes: Int,
)
