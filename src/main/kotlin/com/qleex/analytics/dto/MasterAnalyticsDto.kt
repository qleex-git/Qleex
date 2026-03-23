package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics
import java.util.UUID

data class MasterAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val totalActive: Long,
    val newInPeriod: Long,
    val avgBookingsPerMaster: Double,
    val topMasters: List<MasterRankingDto>,
) : PeriodScopedAnalytics

data class MasterRankingDto(
    val masterId: UUID,
    val displayName: String,
    val city: String,
    val totalBookings: Long,
    val completedBookings: Long,
    val completionRate: Double?,
    val avgResponseMinutes: Double?,
)
