package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class GeographicAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val cities: List<CityMetrics>,
) : PeriodScopedAnalytics

data class CityMetrics(
    val city: String,
    val bookings: Long,
    val revenueKopecks: Long,
    val masters: Long,
    val growthPercent: Double?,
)
