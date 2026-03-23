package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics
import java.time.LocalDate

data class NotificationAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val totalSent: Long,
    val totalFailed: Long,
    val totalPending: Long,
    val deliveryRate: Double,
    val byChannel: List<ChannelBreakdown>,
    val byEventType: List<EventTypeBreakdown>,
    val failureBreakdown: Map<String, Long>,
    val timeline: List<NotificationTimelinePoint>,
) : PeriodScopedAnalytics

data class ChannelBreakdown(
    val channel: String,
    val sent: Long,
    val failed: Long,
    val pending: Long,
    val deliveryRate: Double,
)

data class EventTypeBreakdown(
    val eventType: String,
    val total: Long,
    val sent: Long,
    val failed: Long,
)

data class NotificationTimelinePoint(
    val date: LocalDate,
    val sent: Long,
    val failed: Long,
)
