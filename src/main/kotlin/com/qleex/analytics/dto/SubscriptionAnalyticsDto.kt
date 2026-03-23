package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class SubscriptionAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val planDistribution: Map<String, Long>,
    val commissionRevenueKopecks: Long,
    val avgRevenuePerPlanKopecks: Map<String, Long>,
) : PeriodScopedAnalytics
