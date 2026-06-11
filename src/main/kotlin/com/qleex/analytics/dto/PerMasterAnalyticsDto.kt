package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics
import java.util.UUID

data class PerMasterAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val masterId: UUID,
    val displayName: String,
    val city: String?,
    val isActive: Boolean,
    val phoneMasked: String?,
    val emailMasked: String?,
    val totalBookings: Long,
    val pendingBookings: Long,
    val confirmedBookings: Long,
    val completedBookings: Long,
    val cancelledByClient: Long,
    val cancelledByMaster: Long,
    val noShowBookings: Long,
    val completionRate: Double?,
    val avgResponseMinutes: Double?,
    val uniqueClients: Long,
    val gmvKopecks: Long,
    // Booking-derived realized revenue for this master ("по броням"). Always populated, real offline.
    val masterRevenueGrossKopecks: Long,
    val bookedPipelineKopecks: Long,
    val masterPaidOutKopecks: Long,
    val masterPendingPayoutKopecks: Long,
    val bookingTimeline: List<TimelinePoint>,
    val deltaBookings: Double?,
    val avgRating: Double?,
    val reviewCount: Long,
) : PeriodScopedAnalytics
