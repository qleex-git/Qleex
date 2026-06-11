package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics
import java.time.Instant
import java.util.UUID

data class PerClientAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val userId: UUID,
    val name: String?,
    val phoneMasked: String?,
    val emailMasked: String?,
    val role: String,
    val status: String,
    // Lifetime (unbounded) — independent of the selected period.
    val memberSince: Instant,
    val lastLoginAt: Instant?,
    val lastBookingAt: Instant?,
    val lifetimeBookings: Long,
    val lifetimeCompleted: Long,
    val lifetimeSpentKopecks: Long,
    val uniqueMasters: Long,
    // Period-scoped (respects the 90-day cap).
    val totalBookings: Long,
    val completedBookings: Long,
    val cancelledByClient: Long,
    val cancelledByMaster: Long,
    val cancelledBySystem: Long,
    val noShowBookings: Long,
    val spentInPeriodKopecks: Long,
    val deltaBookings: Double?,
    val bookingTimeline: List<TimelinePoint>,
    val topMasters: List<ClientTopMasterDto>,
) : PeriodScopedAnalytics

data class ClientTopMasterDto(
    val masterId: UUID,
    val displayName: String,
    val completedBookings: Long,
)
