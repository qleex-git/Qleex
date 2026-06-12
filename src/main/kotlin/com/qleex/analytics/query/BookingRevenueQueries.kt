package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.UUID

/**
 * Booking-derived (offline-safe) revenue aggregation.
 *
 * Settlement source is chosen PER BOOKING, never by a global flag: a booking that has a
 * captured payment is reported via [MoneyAggregation] (payment settlement); every other
 * completed booking contributes here from its price snapshot. "Offline / Online" is a
 * presentation label, not a query switch — so a period spanning the payments cutover is
 * never double-counted nor under-counted.
 *
 * CONTRACT (one number = one definition; mirrors docs/runbooks/analytics-metric-dictionary.md):
 * - GROSS         = SUM(service_price_snapshot_kopecks) WHERE status='COMPLETED', period by completed_at.
 *                   service_price_snapshot_kopecks is GROSS (pre-discount): BookingService/PaymentCreationService
 *                   compute effectivePrice = snapshot - discount, so the snapshot itself excludes discounts.
 * - DISCOUNTS     = SUM(discount_amount_kopecks)  same filter.
 * - GIFT_CARDS    = SUM(gift_card_amount_kopecks) same filter.
 * - NET_BOOKED    = GROSS - DISCOUNTS - GIFT_CARDS (computed in Kotlin; pure booking-side, never mixes payment fields).
 * - BOOKED_PIPELINE = SUM(service_price_snapshot_kopecks) WHERE status IN ('PENDING','CONFIRMED') AND starts_at >= now().
 * - NO_SHOW_LOST  = SUM(service_price_snapshot_kopecks) WHERE status='NO_SHOW', period by no_show_at (+ count).
 *
 * Daily buckets use DATE(completed_at AT TIME ZONE 'UTC') so booking and payment timelines align on the
 * same correct UTC day boundary (see MoneyAggregation.revenueByDay).
 *
 * All money in kopecks (Long). Display layer converts ÷100 to rubles.
 */
@Component
@org.springframework.transaction.annotation.Transactional(readOnly = true)
class BookingRevenueQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    /** Realized gross revenue from completed bookings in the period (by completed_at). */
    fun grossKopecks(period: AnalyticsPeriod): Long = completedSum("service_price_snapshot_kopecks", period)

    fun discountsKopecks(period: AnalyticsPeriod): Long = completedSum("discount_amount_kopecks", period)

    fun giftCardsKopecks(period: AnalyticsPeriod): Long = completedSum("gift_card_amount_kopecks", period)

    private fun completedSum(column: String, period: AnalyticsPeriod): Long {
        // Defensive: keep the same allow-list discipline as the payments helpers, even though
        // every caller passes a hard-coded literal column.
        requireColumn(column)
        return queryLong(
            """SELECT COALESCE(SUM($column), 0) FROM bookings
               WHERE status = 'COMPLETED' AND completed_at >= ?1 AND completed_at < ?2""".trimIndent(),
            period.fromInstant, period.toInstant,
        )
    }

    /** Per-master realized gross (by completed_at). Backs PerMasterAnalyticsDto. */
    fun grossKopecksForMaster(masterId: UUID, period: AnalyticsPeriod): Long = queryLong(
        """SELECT COALESCE(SUM(service_price_snapshot_kopecks), 0) FROM bookings
           WHERE master_id = ?1 AND status = 'COMPLETED' AND completed_at >= ?2 AND completed_at < ?3""".trimIndent(),
        masterId, period.fromInstant, period.toInstant,
    )

    /** Upcoming booked-but-not-realized revenue (PENDING/CONFIRMED with a future start). */
    fun bookedPipelineKopecks(): Long = queryLong(
        """SELECT COALESCE(SUM(service_price_snapshot_kopecks), 0) FROM bookings
           WHERE status IN ('PENDING', 'CONFIRMED') AND starts_at >= now()""".trimIndent(),
    )

    fun bookedPipelineKopecksForMaster(masterId: UUID): Long = queryLong(
        """SELECT COALESCE(SUM(service_price_snapshot_kopecks), 0) FROM bookings
           WHERE master_id = ?1 AND status IN ('PENDING', 'CONFIRMED') AND starts_at >= now()""".trimIndent(),
        masterId,
    )

    /** Lost gross from no-shows in the period (by no_show_at). */
    fun noShowLostGrossKopecks(period: AnalyticsPeriod): Long = queryLong(
        """SELECT COALESCE(SUM(service_price_snapshot_kopecks), 0) FROM bookings
           WHERE status = 'NO_SHOW' AND no_show_at >= ?1 AND no_show_at < ?2""".trimIndent(),
        period.fromInstant, period.toInstant,
    )

    fun noShowCount(period: AnalyticsPeriod): Long = queryLong(
        """SELECT COUNT(*) FROM bookings
           WHERE status = 'NO_SHOW' AND no_show_at >= ?1 AND no_show_at < ?2""".trimIndent(),
        period.fromInstant, period.toInstant,
    )

    /** Booking channel breakdown for the period: count, completed, realized revenue per source. */
    fun bySource(period: AnalyticsPeriod): List<com.qleex.analytics.dto.SourceCount> {
        val rows = em.nativeQueryRows(
            """
            SELECT source, COUNT(*),
                   COUNT(*) FILTER (WHERE status = 'COMPLETED'),
                   COALESCE(SUM(service_price_snapshot_kopecks) FILTER (WHERE status = 'COMPLETED'), 0)
            FROM bookings WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY source ORDER BY 2 DESC
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )
        return rows.map {
            com.qleex.analytics.dto.SourceCount(
                source = it[0] as String,
                bookings = (it[1] as Number).toLong(),
                completed = (it[2] as Number).toLong(),
                revenueKopecks = (it[3] as Number).toLong(),
            )
        }
    }

    /** Daily realized gross, bucketed by UTC day so it aligns with the payment timeline. */
    fun grossByDay(period: AnalyticsPeriod): List<Pair<LocalDate, Long>> {
        val rows = em.nativeQueryRows(
            """
            SELECT DATE(completed_at AT TIME ZONE 'UTC') AS d,
                   COALESCE(SUM(service_price_snapshot_kopecks), 0) AS gross
            FROM bookings
            WHERE status = 'COMPLETED' AND completed_at >= ?1 AND completed_at < ?2
            GROUP BY DATE(completed_at AT TIME ZONE 'UTC') ORDER BY d
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )
        return rows.map { (it[0] as LocalDate) to (it[1] as Number).toLong() }
    }
}
