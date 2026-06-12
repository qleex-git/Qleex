package com.qleex.analytics.dto

import com.qleex.analytics.PeriodScopedAnalytics
import java.util.UUID

data class SupportAnalyticsDto(
    override val meta: AnalyticsResponseMeta,
    val totalTickets: Long,
    val openTickets: Long,
    val avgCsat: Double?,
    val csatCount: Long,
    val avgFirstReplyMinutes: Double?,
    val medianFirstReplyMinutes: Double?,
    val p95FirstReplyMinutes: Double?,
    val avgResolutionMinutes: Double?,
    val medianResolutionMinutes: Double?,
    val byStatus: Map<String, Long>,
    val byType: Map<String, Long>,
    val byCategory: Map<String, Long>,
    val bySeverity: Map<String, Long>,
    val timeline: List<TimelinePoint>,
    val backlog: SupportBacklogDto,
    val agentWorkload: List<AgentWorkloadDto>,
    val isBackfilledDataIncluded: Boolean,
) : PeriodScopedAnalytics

data class SupportBacklogDto(
    val under24h: Long,
    val under48h: Long,
    val under7d: Long,
    val over7d: Long,
    val unassigned: Long,
)

data class AgentWorkloadDto(
    val agentId: UUID,
    val agentName: String,
    val assignedOpen: Long,
    val resolvedInPeriod: Long,
    val avgResolutionMinutes: Double?,
)
