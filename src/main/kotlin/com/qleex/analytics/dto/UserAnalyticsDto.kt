package com.qleex.analytics.dto

import java.time.LocalDate

data class UserAnalyticsDto(
    val dau: Long,
    val wau: Long,
    val mau: Long,
    val newUsersTimeline: List<TimelinePoint>,
    val activeUsersTimeline: List<TimelinePoint>,
    val usersByProvider: Map<String, Long>,
    val usersByRole: Map<String, Long>,
    val retentionCohorts: List<RetentionCohort>,
)

data class TimelinePoint(
    val date: LocalDate,
    val value: Long,
)

data class RetentionCohort(
    val cohortWeek: LocalDate,
    val cohortSize: Long,
    val retentionByWeek: List<Double>,
)
