package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Payout-derived metrics. The ONLY source of "выплачено / не выплачено".
 *
 * CONTRACT:
 * - PAID_OUT = SUM(net_amount_kopecks) WHERE status='SUCCEEDED', period by processed_at.
 * - PENDING  = SUM(net_amount_kopecks) WHERE status IN ('PENDING','PROCESSING') — current backlog,
 *              NOT period-scoped, NOT computed as net - paidOut. Offline = real 0 (no payout rows).
 *
 * payouts.status ∈ ('PENDING','PROCESSING','SUCCEEDED','FAILED','CANCELLED'); master_id present.
 * All money in kopecks (Long).
 */
@Component
class PayoutAnalyticsQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun paidOutKopecks(period: AnalyticsPeriod): Long = queryLong(
        """SELECT COALESCE(SUM(net_amount_kopecks), 0) FROM payouts
           WHERE status = 'SUCCEEDED' AND processed_at >= ?1 AND processed_at < ?2""".trimIndent(),
        period.fromInstant, period.toInstant,
    )

    fun pendingPayoutKopecks(): Long = queryLong(
        """SELECT COALESCE(SUM(net_amount_kopecks), 0) FROM payouts
           WHERE status IN ('PENDING', 'PROCESSING')""".trimIndent(),
    )

    fun paidOutKopecksForMaster(masterId: UUID, period: AnalyticsPeriod): Long = queryLong(
        """SELECT COALESCE(SUM(net_amount_kopecks), 0) FROM payouts
           WHERE master_id = ?1 AND status = 'SUCCEEDED' AND processed_at >= ?2 AND processed_at < ?3""".trimIndent(),
        masterId, period.fromInstant, period.toInstant,
    )

    fun pendingPayoutKopecksForMaster(masterId: UUID): Long = queryLong(
        """SELECT COALESCE(SUM(net_amount_kopecks), 0) FROM payouts
           WHERE master_id = ?1 AND status IN ('PENDING', 'PROCESSING')""".trimIndent(),
        masterId,
    )
}
