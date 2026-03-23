package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class ClientInsightsDto(
    override val meta: AnalyticsResponseMeta,
    val totalClients: Long,
    val newClients: Long,
    val deltaNewClients: Double?,
    val bookingClients: Long,
    val repeatClientRate: Double,
    val avgBookingsPerClient: Double,
    val churnedClients: Long?,
    val churnRate: Double?,
    val registrationTimeline: List<TimelinePoint>,
    val clientsBySource: Map<String, Long>,
) : PeriodScopedAnalytics
