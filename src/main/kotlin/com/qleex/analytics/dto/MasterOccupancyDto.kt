package com.qleex.analytics.dto

/** Workload band derived from occupancy %. UNKNOWN when no schedule (available = 0 → percent null). */
enum class WorkloadState {
    UNDERUTILIZED, NORMAL, HIGH_LOAD, UNKNOWN;

    companion object {
        fun from(percent: Double?): WorkloadState = when {
            percent == null -> UNKNOWN
            percent < 40.0 -> UNDERUTILIZED
            percent > 80.0 -> HIGH_LOAD
            else -> NORMAL
        }
    }
}

/**
 * #11 финмодуль — Фаза 7 KPI: how full a master's working time is over the period.
 * `occupancyPercent = bookedMinutes / availableMinutes × 100` (null when there is no schedule).
 * `availableMinutes` = schedule blocks × matching weekdays in the period; `bookedMinutes` = non-cancelled
 * booking durations by `starts_at`. `deltaOccupancyPoints` = percentage-point change vs the preceding
 * equal-length period (null when not comparable).
 */
data class MasterOccupancyDto(
    val meta: AnalyticsResponseMeta,
    val availableMinutes: Long,
    val bookedMinutes: Long,
    val occupancyPercent: Double?,
    val workloadState: WorkloadState,
    val deltaOccupancyPoints: Double? = null,
)
