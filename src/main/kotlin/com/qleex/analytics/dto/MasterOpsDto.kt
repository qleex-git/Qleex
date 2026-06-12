package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

/** Operational quality metrics for a master (period-scoped, booking-derived). */
data class MasterOpsDto(
    override val meta: AnalyticsResponseMeta,
    val totalBookings: Long,
    val completionRate: Double?,
    val noShowRate: Double?,
    val cancellationRate: Double?,
    val responseP50Minutes: Double?,
    val responseP75Minutes: Double?,
    val leadTimeMedianHours: Double?,
    val rebookingRate: Double?,
) : PeriodScopedAnalytics
