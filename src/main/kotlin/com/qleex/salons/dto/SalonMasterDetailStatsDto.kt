package com.qleex.salons.dto

import com.qleex.analytics.PeriodScopedAnalytics
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.TimelinePoint
import java.util.UUID

data class SalonMasterDetailStatsDto(
    override val meta: AnalyticsResponseMeta,
    val salonMasterId: UUID,
    val displayName: String,
    val totalBookings: Long,
    val completedBookings: Long,
    val completionRate: Double?,
    val gmvKopecks: Long,
    val uniqueClients: Long,
    val avgRating: Double?,
    val reviewCount: Long,
    val bookingTimeline: List<TimelinePoint>,
    val revenueTimeline: List<TimelinePoint>,
) : PeriodScopedAnalytics
