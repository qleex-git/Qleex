package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.ChannelBreakdown
import com.qleex.analytics.dto.EventTypeBreakdown
import com.qleex.analytics.dto.NotificationAnalyticsDto
import com.qleex.analytics.dto.NotificationTimelinePoint
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.LocalDate

@Component
class NotificationAnalyticsQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getNotificationAnalytics(period: AnalyticsPeriod): NotificationAnalyticsDto {
        val totalSent = queryLong(
            "SELECT COUNT(*) FROM notification_deliveries WHERE status = 'SENT' AND sent_at >= ?1 AND sent_at < ?2",
            period.fromInstant, period.toInstant,
        )
        val totalFailed = queryLong(
            "SELECT COUNT(*) FROM notification_deliveries WHERE status = 'FAILED' AND failed_at >= ?1 AND failed_at < ?2",
            period.fromInstant, period.toInstant,
        )
        val totalPending = queryLong(
            "SELECT COUNT(*) FROM notification_deliveries WHERE status = 'PENDING'",
        )

        val deliveryRate = if (totalSent + totalFailed > 0) totalSent.toDouble() / (totalSent + totalFailed) * 100 else 0.0

        // Breakdown by channel
        val channelRaw = em.nativeQueryRows(
            """
            SELECT channel, status, COUNT(*)
            FROM notification_deliveries
            WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY channel, status ORDER BY channel, status
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val byChannel = channelRaw.groupBy { it[0] as String }.map { (channel, rows) ->
            val sent = rows.filter { it[1] == "SENT" }.sumOf { (it[2] as Number).toLong() }
            val failed = rows.filter { it[1] == "FAILED" }.sumOf { (it[2] as Number).toLong() }
            val pending = rows.filter { it[1] == "PENDING" }.sumOf { (it[2] as Number).toLong() }
            ChannelBreakdown(
                channel = channel,
                sent = sent,
                failed = failed,
                pending = pending,
                deliveryRate = if (sent + failed > 0) sent.toDouble() / (sent + failed) * 100 else 0.0,
            )
        }

        // Breakdown by event type
        val eventTypeRaw = em.nativeQueryRows(
            """
            SELECT event_type, COUNT(*), COUNT(*) FILTER (WHERE status = 'SENT'), COUNT(*) FILTER (WHERE status = 'FAILED')
            FROM notification_deliveries
            WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY event_type ORDER BY COUNT(*) DESC LIMIT 20
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val byEventType = eventTypeRaw.map {
            EventTypeBreakdown(
                eventType = it[0] as String,
                total = (it[1] as Number).toLong(),
                sent = (it[2] as Number).toLong(),
                failed = (it[3] as Number).toLong(),
            )
        }

        // Failure class breakdown
        val failureRaw = em.nativeQueryRows(
            """
            SELECT COALESCE(failure_class, 'UNKNOWN'), COUNT(*)
            FROM notification_deliveries
            WHERE status = 'FAILED' AND failed_at >= ?1 AND failed_at < ?2
            GROUP BY failure_class ORDER BY COUNT(*) DESC
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )
        val failureBreakdown = failureRaw.associate { it[0] as String to (it[1] as Number).toLong() }

        // Timeline
        val timelineRaw = em.nativeQueryRows(
            """
            SELECT DATE(created_at) AS d,
                   COUNT(*) FILTER (WHERE status = 'SENT') AS sent,
                   COUNT(*) FILTER (WHERE status = 'FAILED') AS failed
            FROM notification_deliveries
            WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY DATE(created_at) ORDER BY d
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val timeline = buildList {
            val dataMap = timelineRaw.associate {
                (it[0] as LocalDate) to NotificationTimelinePoint(
                    date = it[0] as LocalDate,
                    sent = (it[1] as Number).toLong(),
                    failed = (it[2] as Number).toLong(),
                )
            }
            var date = period.from
            val endExclusive = period.to.plusDays(1)
            while (date.isBefore(endExclusive)) {
                add(dataMap[date] ?: NotificationTimelinePoint(date = date, sent = 0, failed = 0))
                date = date.plusDays(1)
            }
        }

        return NotificationAnalyticsDto(
            meta = AnalyticsResponseMeta.from(period),
            totalSent = totalSent,
            totalFailed = totalFailed,
            totalPending = totalPending,
            deliveryRate = deliveryRate,
            byChannel = byChannel,
            byEventType = byEventType,
            failureBreakdown = failureBreakdown,
            timeline = timeline,
        )
    }
}
