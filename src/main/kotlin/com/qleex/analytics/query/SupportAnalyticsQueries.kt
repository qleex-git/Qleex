package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AgentWorkloadDto
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.SupportAnalyticsDto
import com.qleex.analytics.dto.SupportBacklogDto
import com.qleex.analytics.dto.TimelinePoint
import com.qleex.analytics.nativeQueryNullableRows
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/**
 * Support analytics queries.
 *
 * Semantics:
 * - First reply time = firstReplyAt - created_at. NULL firstReplyAt excluded from SLA
 * - Resolution time = resolvedAt - created_at. Latest resolution
 * - openTickets = point-in-time (no period filter)
 * - Workload = current-assignee operational view (NOT historical attribution)
 * - Backfill: resolvedAt from updated_at is approximate. isBackfilledDataIncluded flags this
 * - Percentiles: null if sample < 5
 */
@Component
class SupportAnalyticsQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    companion object {
        private const val MIN_PERCENTILE_SAMPLE = 5L
        private val ALLOWED_BREAKDOWN_COLUMNS = setOf("type", "category", "severity", "status")
    }

    fun getSupportAnalytics(period: AnalyticsPeriod): SupportAnalyticsDto {
        val meta = AnalyticsResponseMeta.from(period)

        val total = countInPeriod("support_tickets", period)
        val openNow = queryLong("SELECT COUNT(*) FROM support_tickets WHERE status IN ('OPEN', 'IN_PROGRESS')")

        val byStatus = statusBreakdown("support_tickets", period)
        val byType = breakdown("type", period)
        val byCategory = breakdown("category", period)
        val bySeverity = breakdown("severity", period)

        val slaCount = queryLong(
            "SELECT COUNT(*) FROM support_tickets WHERE first_reply_at IS NOT NULL AND created_at >= ?1 AND created_at < ?2",
            period.fromInstant, period.toInstant,
        )

        val avgFirstReply = queryDoubleOrNull(
            """SELECT AVG(EXTRACT(EPOCH FROM (first_reply_at - created_at)) / 60)
               FROM support_tickets
               WHERE first_reply_at IS NOT NULL AND created_at >= ?1 AND created_at < ?2""".trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val medianFirstReply = if (slaCount >= MIN_PERCENTILE_SAMPLE) queryDoubleOrNull(
            """SELECT PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (first_reply_at - created_at)) / 60)
               FROM support_tickets
               WHERE first_reply_at IS NOT NULL AND created_at >= ?1 AND created_at < ?2""".trimIndent(),
            period.fromInstant, period.toInstant,
        ) else null

        val p95FirstReply = if (slaCount >= MIN_PERCENTILE_SAMPLE) queryDoubleOrNull(
            """SELECT PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (first_reply_at - created_at)) / 60)
               FROM support_tickets
               WHERE first_reply_at IS NOT NULL AND created_at >= ?1 AND created_at < ?2""".trimIndent(),
            period.fromInstant, period.toInstant,
        ) else null

        val resolutionCount = queryLong(
            "SELECT COUNT(*) FROM support_tickets WHERE resolved_at IS NOT NULL AND created_at >= ?1 AND created_at < ?2",
            period.fromInstant, period.toInstant,
        )

        val avgResolution = queryDoubleOrNull(
            """SELECT AVG(EXTRACT(EPOCH FROM (resolved_at - created_at)) / 60)
               FROM support_tickets
               WHERE resolved_at IS NOT NULL AND created_at >= ?1 AND created_at < ?2""".trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val medianResolution = if (resolutionCount >= MIN_PERCENTILE_SAMPLE) queryDoubleOrNull(
            """SELECT PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (resolved_at - created_at)) / 60)
               FROM support_tickets
               WHERE resolved_at IS NOT NULL AND created_at >= ?1 AND created_at < ?2""".trimIndent(),
            period.fromInstant, period.toInstant,
        ) else null

        val timelineRaw = em.nativeQueryRows(
            """SELECT DATE(created_at AT TIME ZONE 'UTC'), COUNT(*)
               FROM support_tickets
               WHERE created_at >= ?1 AND created_at < ?2
               GROUP BY DATE(created_at AT TIME ZONE 'UTC')""".trimIndent(),
            period.fromInstant, period.toInstant,
        ).map { (it[0] as java.sql.Date).toLocalDate() to (it[1] as Number).toLong() }

        val timeline = zeroFilledTimeline(timelineRaw, period).map { TimelinePoint(it.first, it.second) }

        val backlog = queryBacklog()
        val workload = queryWorkload(period)

        // Check if approximate backfill data is included in the period
        val backfilledCount = queryLong(
            """SELECT COUNT(*) FROM support_tickets
               WHERE resolved_at IS NOT NULL AND created_at >= ?1 AND created_at < ?2
               AND ABS(EXTRACT(EPOCH FROM (resolved_at - updated_at))) < 2""".trimIndent(),
            period.fromInstant, period.toInstant,
        )

        // CSAT — average rating + count, by rating created_at.
        val csatRow = em.nativeQueryRows(
            """SELECT AVG(score), COUNT(*) FROM support_ticket_ratings
               WHERE created_at >= ?1 AND created_at < ?2""".trimIndent(),
            period.fromInstant, period.toInstant,
        ).first()
        val avgCsat = (csatRow[0] as? Number)?.toDouble()
        val csatCount = (csatRow[1] as Number).toLong()

        return SupportAnalyticsDto(
            meta = meta,
            totalTickets = total,
            openTickets = openNow,
            avgCsat = avgCsat,
            csatCount = csatCount,
            avgFirstReplyMinutes = avgFirstReply,
            medianFirstReplyMinutes = medianFirstReply,
            p95FirstReplyMinutes = p95FirstReply,
            avgResolutionMinutes = avgResolution,
            medianResolutionMinutes = medianResolution,
            byStatus = byStatus,
            byType = byType,
            byCategory = byCategory,
            bySeverity = bySeverity,
            timeline = timeline,
            backlog = backlog,
            agentWorkload = workload,
            isBackfilledDataIncluded = backfilledCount > 0,
        )
    }

    private fun breakdown(column: String, period: AnalyticsPeriod): Map<String, Long> {
        require(column in ALLOWED_BREAKDOWN_COLUMNS) { "Invalid breakdown column: $column" }
        val rows = em.nativeQueryRows(
            "SELECT $column, COUNT(*) FROM support_tickets WHERE created_at >= ?1 AND created_at < ?2 GROUP BY $column",
            period.fromInstant, period.toInstant,
        )
        return rows.associate { (it[0] as String) to (it[1] as Number).toLong() }
    }

    private fun queryBacklog(): SupportBacklogDto {
        val now = Instant.now()
        return SupportBacklogDto(
            under24h = queryLong(
                "SELECT COUNT(*) FROM support_tickets WHERE status IN ('OPEN','IN_PROGRESS') AND created_at >= ?1",
                now.minusSeconds(86400),
            ),
            under48h = queryLong(
                "SELECT COUNT(*) FROM support_tickets WHERE status IN ('OPEN','IN_PROGRESS') AND created_at >= ?1 AND created_at < ?2",
                now.minusSeconds(172800), now.minusSeconds(86400),
            ),
            under7d = queryLong(
                "SELECT COUNT(*) FROM support_tickets WHERE status IN ('OPEN','IN_PROGRESS') AND created_at >= ?1 AND created_at < ?2",
                now.minusSeconds(604800), now.minusSeconds(172800),
            ),
            over7d = queryLong(
                "SELECT COUNT(*) FROM support_tickets WHERE status IN ('OPEN','IN_PROGRESS') AND created_at < ?1",
                now.minusSeconds(604800),
            ),
            unassigned = queryLong(
                "SELECT COUNT(*) FROM support_tickets WHERE status IN ('OPEN','IN_PROGRESS') AND assigned_to IS NULL",
            ),
        )
    }

    private fun queryWorkload(period: AnalyticsPeriod): List<AgentWorkloadDto> {
        val rows = em.nativeQueryNullableRows(
            """SELECT u.id, u.name,
                 COUNT(*) FILTER (WHERE st.status IN ('OPEN','IN_PROGRESS')) AS assigned_open,
                 COUNT(*) FILTER (WHERE st.resolved_at >= ?1 AND st.resolved_at < ?2) AS resolved_in_period,
                 AVG(EXTRACT(EPOCH FROM (st.resolved_at - st.created_at)) / 60)
                     FILTER (WHERE st.resolved_at >= ?1 AND st.resolved_at < ?2) AS avg_resolution
               FROM support_tickets st
               JOIN users u ON u.id = st.assigned_to
               WHERE st.assigned_to IS NOT NULL
               GROUP BY u.id, u.name""".trimIndent(),
            period.fromInstant, period.toInstant,
        )
        return rows.map { row ->
            AgentWorkloadDto(
                agentId = row[0] as UUID,
                agentName = (row[1] as? String) ?: "Unknown",
                assignedOpen = (row[2] as Number).toLong(),
                resolvedInPeriod = (row[3] as Number).toLong(),
                avgResolutionMinutes = (row[4] as? Number)?.toDouble(),
            )
        }
    }
}
