package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class ServiceAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val topServices: List<ServiceRankingDto>,
    // Money is Long everywhere (project invariant) so the generated mobile client
    // models every monetary field as one type. avgPrice is rubles (AVG of
    // price_kopecks/100); widened from Int — see ServiceQueries.
    val avgPrice: Long,
    val avgDurationMinutes: Int,
) : PeriodScopedAnalytics

data class ServiceRankingDto(
    val name: String,
    val totalBookings: Long,
    val completedBookings: Long,
    val avgPrice: Long,
    val avgDurationMinutes: Int,
)
