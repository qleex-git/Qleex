package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class ServiceAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val topServices: List<ServiceRankingDto>,
    val avgPrice: Int,
    val avgDurationMinutes: Int,
) : PeriodScopedAnalytics

data class ServiceRankingDto(
    val name: String,
    val totalBookings: Long,
    val completedBookings: Long,
    val avgPrice: Int,
    val avgDurationMinutes: Int,
)
