package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.MasterOpsDto
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * Per-master operational quality metrics (no-show / cancellation rates, response-time
 * percentiles, booking lead time, rebooking rate). Booking-derived, period-scoped.
 */
@Component
class MasterOpsQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    @Transactional(readOnly = true)
    fun getOps(masterId: UUID, period: AnalyticsPeriod): MasterOpsDto {
        // Outcome counts in the period (by created_at).
        val counts = em.nativeQueryRows(
            """
            SELECT COUNT(*),
                   COUNT(*) FILTER (WHERE status = 'COMPLETED'),
                   COUNT(*) FILTER (WHERE status = 'NO_SHOW'),
                   COUNT(*) FILTER (WHERE status = 'CANCELLED')
            FROM bookings WHERE master_id = ?1 AND created_at >= ?2 AND created_at < ?3
            """.trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        ).first()
        val total = (counts[0] as Number).toLong()
        val completed = (counts[1] as Number).toLong()
        val noShow = (counts[2] as Number).toLong()
        val cancelled = (counts[3] as Number).toLong()
        val terminal = completed + noShow + cancelled

        // Response (confirm) latency + booking lead time percentiles.
        val pct = em.nativeQueryRows(
            """
            SELECT
              PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (updated_at - created_at)) / 60)
                FILTER (WHERE status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW')),
              PERCENTILE_CONT(0.75) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (updated_at - created_at)) / 60)
                FILTER (WHERE status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW')),
              PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (starts_at - created_at)) / 3600)
            FROM bookings WHERE master_id = ?1 AND created_at >= ?2 AND created_at < ?3
            """.trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        ).first()

        // Rebooking rate (lifetime): share of this master's clients who booked more than once.
        val rebook = em.nativeQueryRows(
            """
            SELECT COUNT(*) FILTER (WHERE c > 1), COUNT(*)
            FROM (SELECT client_id, COUNT(*) AS c FROM bookings WHERE master_id = ?1 GROUP BY client_id) sub
            """.trimIndent(),
            masterId,
        ).first()
        val repeatClients = (rebook[0] as Number).toLong()
        val uniqueClients = (rebook[1] as Number).toLong()

        return MasterOpsDto(
            meta = AnalyticsResponseMeta.from(period),
            totalBookings = total,
            completionRate = safePercent(completed, terminal, minSample = 5),
            noShowRate = safePercent(noShow, terminal, minSample = 5),
            cancellationRate = safePercent(cancelled, terminal, minSample = 5),
            responseP50Minutes = (pct[0] as? Number)?.toDouble(),
            responseP75Minutes = (pct[1] as? Number)?.toDouble(),
            leadTimeMedianHours = (pct[2] as? Number)?.toDouble(),
            rebookingRate = safePercent(repeatClients, uniqueClients, minSample = 3),
        )
    }
}
