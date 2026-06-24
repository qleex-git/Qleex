package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * "Возврат клиентов" recovered-revenue read-model. Joins the win-back reminder ledger
 * (retention_reminders.converted_booking_id, written by RebookAttributionService) to the bookings
 * it converted. CONSERVATIVE: only COMPLETED bookings count, period by completed_at — a converted
 * booking contributes ₽ only once the visit actually happens (a no-show recovers nothing).
 *
 * All money in kopecks (Long); display ÷100 → rubles. Table/column names are hardcoded literals
 * (no dynamic-table path), so the allow-list discipline in AnalyticsQuerySupport doesn't apply.
 */
@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class RetentionRevenueQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun recoveredKopecksForMaster(masterId: UUID, period: AnalyticsPeriod): Long = queryLong(
        // Same realized-income blend as MasterIncomeQueries.INCOME: a captured DEPOSIT payment if one
        // exists, else gross snapshot net of discount. `payments` is UNIQUE(booking_id, role), so the
        // LEFT JOIN on a captured DEPOSIT row can't fan out. Identical to the old raw-snapshot sum while
        // payments/discounts are off; stays correct once either ships (was the one income query that
        // hadn't adopted the blend).
        """SELECT COALESCE(SUM(COALESCE(p.captured_amount_kopecks,
                                        b.service_price_snapshot_kopecks - b.discount_amount_kopecks)), 0)
           FROM retention_reminders rr
           JOIN bookings b ON b.id = rr.converted_booking_id
           LEFT JOIN payments p ON p.booking_id = b.id AND p.status = 'CAPTURED' AND p.role = 'DEPOSIT'
           WHERE rr.master_id = ?1 AND b.status = 'COMPLETED'
             AND b.completed_at >= ?2 AND b.completed_at < ?3""".trimIndent(),
        masterId, period.fromInstant, period.toInstant,
    )

    fun recoveredCountForMaster(masterId: UUID, period: AnalyticsPeriod): Long = queryLong(
        """SELECT COUNT(*)
           FROM retention_reminders rr JOIN bookings b ON b.id = rr.converted_booking_id
           WHERE rr.master_id = ?1 AND b.status = 'COMPLETED'
             AND b.completed_at >= ?2 AND b.completed_at < ?3""".trimIndent(),
        masterId, period.fromInstant, period.toInstant,
    )

    /** Win-back reminders dispatched in the period (by dispatched_at) — the send volume for the dashboard. */
    fun sentCountForMaster(masterId: UUID, period: AnalyticsPeriod): Long = queryLong(
        """SELECT COUNT(*) FROM retention_reminders
           WHERE master_id = ?1 AND status = 'DISPATCHED'
             AND dispatched_at >= ?2 AND dispatched_at < ?3""".trimIndent(),
        masterId, period.fromInstant, period.toInstant,
    )
}
