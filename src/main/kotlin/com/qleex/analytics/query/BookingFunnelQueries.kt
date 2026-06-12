package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.FunnelDto
import com.qleex.analytics.dto.FunnelStep
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/**
 * Search→booking funnel reconstructed from analytics_events: distinct sessions that reached each
 * stage. Uses the events the booking flow already emits (no new instrumentation).
 */
@Component
class BookingFunnelQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    @Transactional(readOnly = true)
    fun getFunnel(period: AnalyticsPeriod): FunnelDto {
        val steps = STAGES.map { (event, label) ->
            val sessions = queryLong(
                """SELECT COUNT(DISTINCT session_id) FROM analytics_events
                   WHERE event_name = ?1 AND session_id IS NOT NULL
                     AND created_at >= ?2 AND created_at < ?3""".trimIndent(),
                event, period.fromInstant, period.toInstant,
            )
            label to sessions
        }
        val first = steps.firstOrNull()?.second ?: 0L
        val result = steps.mapIndexed { i, (label, count) ->
            val prev = if (i == 0) null else steps[i - 1].second
            FunnelStep(
                name = label,
                count = count,
                conversionFromPrevious = if (prev == null || prev == 0L) null else count.toDouble() / prev * 100,
                conversionFromFirst = if (first == 0L) null else count.toDouble() / first * 100,
            )
        }
        return FunnelDto(meta = AnalyticsResponseMeta.from(period), steps = result)
    }

    companion object {
        private val STAGES = listOf(
            "booking_started" to "Начало",
            "service_selected" to "Услуга выбрана",
            "slot_selected" to "Слот выбран",
            "booking_confirmed" to "Подтверждение",
            "booking_success" to "Запись создана",
        )
    }
}
