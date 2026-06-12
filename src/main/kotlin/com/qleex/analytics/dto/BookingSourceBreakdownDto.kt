package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

/** Booking channel attribution breakdown for the period. */
data class BookingSourceBreakdownDto(
    override val meta: AnalyticsResponseMeta,
    val bySource: List<SourceCount>,
) : PeriodScopedAnalytics

data class SourceCount(
    val source: String,
    val bookings: Long,
    val completed: Long,
    val revenueKopecks: Long,
)
