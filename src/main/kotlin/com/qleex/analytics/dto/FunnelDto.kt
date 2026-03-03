package com.qleex.analytics.dto

data class FunnelDto(
    val steps: List<FunnelStep>,
)

data class FunnelStep(
    val name: String,
    val count: Long,
    val conversionFromPrevious: Double?,
    val conversionFromFirst: Double?,
)
