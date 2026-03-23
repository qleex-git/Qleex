package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class MasterPeakTimesDto(
    override val meta: AnalyticsResponseMeta,
    val peakHours: List<HourCount>,
    val peakDays: List<DayCount>,
) : PeriodScopedAnalytics
