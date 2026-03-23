package com.qleex.analytics

import com.qleex.analytics.query.AnalyticsQuerySupport
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Single authoritative source for booking outcome breakdown.
 * Every analytics surface that shows completion/cancellation/no-show rates
 * MUST use this aggregator to ensure MetricDefinitions compliance.
 *
 * Key contract:
 * - completionRate = COMPLETED / (COMPLETED + CANCELLED_BY_MASTER + NO_SHOW)
 *   Client cancels are EXCLUDED from denominator (not master's fault).
 * - completionRate is null when denominator < COMPLETION_RATE_MIN_SAMPLE (unreliable with few data points).
 * - All statuses are accounted for: sum of individual counts == total.
 */
@Component
class BookingOutcomeAggregator(em: EntityManager) : AnalyticsQuerySupport(em) {

    data class BookingOutcome(
        val pending: Long,
        val confirmed: Long,
        val completed: Long,
        val cancelledByClient: Long,
        val cancelledByMaster: Long,
        val cancelledBySystem: Long,
        val noShow: Long,
        val clientArrived: Long,
    ) {
        val total: Long get() = pending + confirmed + completed + cancelledByClient + cancelledByMaster + cancelledBySystem + noShow +
            clientArrived

        /**
         * Per MetricDefinitions.COMPLETION_EXCLUDES_CLIENT_CANCEL:
         * COMPLETED / (COMPLETED + CANCELLED_BY_MASTER + NO_SHOW).
         * Null when denominator < min sample (unreliable).
         */
        val completionRate: Double? get() {
            val denominator = completed + cancelledByMaster + noShow
            return if (denominator < COMPLETION_RATE_MIN_SAMPLE) null
            else completed.toDouble() / denominator * 100
        }

        /** All cancellations / total. Null if total = 0. */
        val cancellationRate: Double? get() {
            val cancelled = cancelledByClient + cancelledByMaster + cancelledBySystem
            return if (total == 0L) null else cancelled.toDouble() / total * 100
        }

        /** No-show / total. Null if total = 0. */
        val noShowRate: Double? get() =
            if (total == 0L) null else noShow.toDouble() / total * 100

        companion object {
            const val COMPLETION_RATE_MIN_SAMPLE = 10L

            val EMPTY = BookingOutcome(0, 0, 0, 0, 0, 0, 0, 0)
        }
    }

    /**
     * Aggregate booking outcomes for a period, optionally filtered by master.
     * Uses a single query with FILTER(WHERE) for efficiency.
     */
    fun aggregate(period: AnalyticsPeriod, masterIdFilter: UUID? = null): BookingOutcome {
        val masterClause = if (masterIdFilter != null) " AND master_id = ?3" else ""
        val sql = """
            SELECT
                COUNT(*) FILTER (WHERE status = 'PENDING') AS pending,
                COUNT(*) FILTER (WHERE status = 'CONFIRMED') AS confirmed,
                COUNT(*) FILTER (WHERE status = 'COMPLETED') AS completed,
                COUNT(*) FILTER (WHERE status = 'CANCELLED' AND cancelled_by = 'CLIENT') AS cancelled_client,
                COUNT(*) FILTER (WHERE status = 'CANCELLED' AND cancelled_by = 'MASTER') AS cancelled_master,
                COUNT(*) FILTER (WHERE status = 'CANCELLED' AND (cancelled_by = 'SYSTEM' OR cancelled_by IS NULL)) AS cancelled_system,
                COUNT(*) FILTER (WHERE status = 'NO_SHOW') AS no_show,
                COUNT(*) FILTER (WHERE status = 'CLIENT_ARRIVED') AS client_arrived
            FROM bookings
            WHERE created_at >= ?1 AND created_at < ?2$masterClause
        """.trimIndent()

        val q = em.createNativeQuery(sql)
        q.setParameter(1, period.fromInstant)
        q.setParameter(2, period.toInstant)
        if (masterIdFilter != null) q.setParameter(3, masterIdFilter)

        @Suppress("UNCHECKED_CAST")
        val row = q.singleResult as Array<Any?>

        return BookingOutcome(
            pending = (row[0] as Number).toLong(),
            confirmed = (row[1] as Number).toLong(),
            completed = (row[2] as Number).toLong(),
            cancelledByClient = (row[3] as Number).toLong(),
            cancelledByMaster = (row[4] as Number).toLong(),
            cancelledBySystem = (row[5] as Number).toLong(),
            noShow = (row[6] as Number).toLong(),
            clientArrived = (row[7] as Number).toLong(),
        )
    }
}
