package com.qleex.salons.dto

import com.qleex.analytics.PeriodScopedAnalytics
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.DayCount
import com.qleex.analytics.dto.HourCount
import com.qleex.analytics.dto.ServiceBreakdownItem
import java.util.UUID

data class SalonServiceBreakdownDto(
    override val meta: AnalyticsResponseMeta,
    val services: List<ServiceBreakdownItem>,
) : PeriodScopedAnalytics

data class SalonPeakTimesDto(
    override val meta: AnalyticsResponseMeta,
    val peakHours: List<HourCount>,
    val peakDays: List<DayCount>,
) : PeriodScopedAnalytics

data class SalonClientMixDto(
    override val meta: AnalyticsResponseMeta,
    val newClients: Long,
    val returningClients: Long,
    val loyalClients: Long,
    val lapsedClients: Long,
    val totalClients: Long,
    val repeatRate: Double?,
) : PeriodScopedAnalytics

data class SalonOccupancyDto(
    override val meta: AnalyticsResponseMeta,
    val salonOccupancyPercent: Double?,
    val masters: List<MasterOccupancyRow>,
) : PeriodScopedAnalytics

data class MasterOccupancyRow(
    val salonMasterId: UUID,
    val displayName: String,
    val availableMinutes: Long,
    val bookedMinutes: Long,
    val occupancyPercent: Double?,
    val workloadState: WorkloadState,
)

enum class WorkloadState {
    UNDERUTILIZED,
    BALANCED,
    HIGH_LOAD,
    ;

    companion object {
        fun from(occupancyPercent: Double?): WorkloadState = when {
            occupancyPercent == null -> UNDERUTILIZED
            occupancyPercent < 40.0 -> UNDERUTILIZED
            occupancyPercent > 80.0 -> HIGH_LOAD
            else -> BALANCED
        }
    }
}
