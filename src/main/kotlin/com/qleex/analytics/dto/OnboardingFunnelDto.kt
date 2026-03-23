package com.qleex.analytics.dto

data class OnboardingFunnelDto(
    val cohortSize: Long,
    val stages: List<OnboardingStage>,
)

data class OnboardingStage(
    val name: String,
    val count: Long,
)
