package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics

data class MasterDashboardDto(
    override val meta: AnalyticsResponseMeta,
    val totalBookings: Long,
    val completedBookings: Long,
    val completionRate: Double?,
    val deltaBookings: Double?,
    val deltaCompletionRate: Double?,
    val gmvKopecks: Long,
    val deltaGmvPercent: Double?,
    // #11 истинная маржа: COGS списанных материалов за период + (gmv − COGS). Default 0 keeps the
    // dashboard correct when the inventory feature is off (no consumption rows).
    val materialCostKopecks: Long = 0,
    val marginKopecks: Long = gmvKopecks - materialCostKopecks,
    // #11 retail: product-sale revenue over the period — a SEPARATE line from service gmv (no per-service
    // COGS), so it never distorts margin. Default 0 when no retail sold / inventory off.
    val retailIncomeKopecks: Long = 0,
    val uniqueClients: Long,
    val avgRating: Double?,
    val reviewCount: Long,
    val deltaAvgRating: Double?,
    val bookingTimeline: List<TimelinePoint>,
    val revenueTimeline: List<TimelinePoint>,
    val lifetimeRepeatClientRate: Double?,
) : PeriodScopedAnalytics
