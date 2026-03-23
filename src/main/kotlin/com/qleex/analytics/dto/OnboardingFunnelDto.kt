package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class OnboardingFunnelDto(
    override val meta: AnalyticsResponseMeta,
    val cohortSize: Long,
    val stages: List<OnboardingStage>,
) : PeriodScopedAnalytics

data class OnboardingStage(
    val name: String,
    val count: Long,
)
