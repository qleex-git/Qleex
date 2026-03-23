package com.qleex.analytics.dto

import java.time.LocalDate

data class BookingAnalyticsDto(
    val statusBreakdown: Map<String, Long>,
    val timeline: List<BookingTimelinePoint>,
    val avgLeadTimeMinutes: Double?,
    val avgConfirmTimeMinutes: Double?,
    val peakHours: List<HourCount>,
    val peakDays: List<DayCount>,
    val completionRate: Double?,
    val cancellationRate: Double?,
    val noShowRate: Double?,
)

data class BookingTimelinePoint(
    val date: LocalDate,
    val created: Long,
    val completed: Long,
    val cancelled: Long,
)

data class HourCount(
    val hour: Int,
    val count: Long,
)

data class DayCount(
    val day: String,
    val count: Long,
)
