package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class FunnelDto(
    override val meta: AnalyticsResponseMeta,
    val steps: List<FunnelStep>,
) : PeriodScopedAnalytics

data class FunnelStep(
    val name: String,
    val count: Long,
    val conversionFromPrevious: Double?,
    val conversionFromFirst: Double?,
)
