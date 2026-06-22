package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics
import java.util.UUID

data class MasterServiceBreakdownDto(
    override val meta: AnalyticsResponseMeta,
    val services: List<ServiceBreakdownItem>,
) : PeriodScopedAnalytics

data class ServiceBreakdownItem(
    val serviceId: UUID,
    val name: String,
    val bookings: Long,
    val completed: Long,
    val cancelled: Long,
    val revenueKopecks: Long,
    // #11 истинная маржа per-service: COGS списанных материалов + (revenue − COGS). Default 0 keeps
    // the breakdown correct when inventory is off.
    val materialCostKopecks: Long = 0,
    val marginKopecks: Long = revenueKopecks - materialCostKopecks,
    val avgRating: Double?,
    val completionRate: Double?,
)
