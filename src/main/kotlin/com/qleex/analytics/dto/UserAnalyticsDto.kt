package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics
import java.time.LocalDate

data class UserAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val dau: Long,
    val wau: Long,
    val mau: Long,
    val newUsersTimeline: List<TimelinePoint>,
    val activeUsersTimeline: List<TimelinePoint>,
    val usersByProvider: Map<String, Long>,
    val usersByRole: Map<String, Long>,
    val retentionCohorts: List<RetentionCohort>,
) : PeriodScopedAnalytics

data class TimelinePoint(
    val date: LocalDate,
    val value: Long,
)

data class RetentionCohort(
    val cohortWeek: LocalDate,
    val cohortSize: Long,
    val retentionByWeek: List<Double>,
)
