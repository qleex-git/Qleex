package com.qleex.salons

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.TimelinePoint
import com.qleex.analytics.nativeQueryNullableRows
import com.qleex.analytics.nativeQueryRows
import com.qleex.analytics.query.AnalyticsQuerySupport
import com.qleex.salons.dto.SalonDashboardDto
import com.qleex.salons.dto.SalonMasterDetailStatsDto
import com.qleex.salons.dto.SalonMasterStatsRow
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/**
 * Salon-level analytics queries.
 *
 * All queries filter by `bookings.salon_master_id` (not `master_id`).
 * This is intentionally separate from [com.qleex.analytics.BookingOutcomeAggregator]
 * which operates on `master_id`.
 */
@Component
class SalonAnalyticsQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    companion object {
        private const val COMPLETION_RATE_MIN_SAMPLE = 10L
    }

    fun getDashboard(
        salonMasterIds: List<UUID>,
        activeMasterCount: Int,
        period: AnalyticsPeriod,
    ): SalonDashboardDto {
        val meta = AnalyticsResponseMeta.from(period)

        if (salonMasterIds.isEmpty()) {
            return emptyDashboard(meta, activeMasterCount, period)
        }

        val ids = salonMasterIds.toTypedArray()

        // ── Booking outcomes (current period) ──
        val outcome = bookingOutcome(ids, period.fromInstant, period.toInstant)

        // ── Booking outcomes (comparison period) ──
        val prevOutcome = bookingOutcome(ids, period.comparisonFromInstant, period.fromInstant)

        // ── Revenue (current) ──
        val (gmv, platformFee) = revenue(ids, period.fromInstant, period.toInstant)

        // ── Revenue (comparison) ──
        val (prevGmv, _) = revenue(ids, period.comparisonFromInstant, period.fromInstant)

        // ── Unique clients ──
        val uniqueClients = salonQueryLong(
            """SELECT COUNT(DISTINCT client_id) FROM bookings
               WHERE salon_master_id = ANY(?1) AND starts_at >= ?2 AND starts_at < ?3""",
            ids, period.fromInstant, period.toInstant,
        )

        // ── Reviews (weighted average) ──
        val reviewRow = salonQueryNullableRow(
            """SELECT AVG(r.rating), COUNT(r.id)
               FROM reviews r JOIN bookings b ON r.booking_id = b.id
               WHERE b.salon_master_id = ANY(?1) AND b.starts_at >= ?2 AND b.starts_at < ?3""",
            ids, period.fromInstant, period.toInstant,
        )
        val avgRating = (reviewRow?.get(0) as? Number)?.toDouble()
        val reviewCount = (reviewRow?.get(1) as? Number)?.toLong() ?: 0L

        // ── Booking timeline ──
        val bookingTimelineRaw = salonQueryRows(
            """SELECT DATE(starts_at AT TIME ZONE 'UTC'), COUNT(*)
               FROM bookings
               WHERE salon_master_id = ANY(?1) AND starts_at >= ?2 AND starts_at < ?3
               GROUP BY DATE(starts_at AT TIME ZONE 'UTC')""",
            ids, period.fromInstant, period.toInstant,
        ).map { (it[0] as java.sql.Date).toLocalDate() to (it[1] as Number).toLong() }
        val bookingTimeline = zeroFilledTimeline(bookingTimelineRaw, period)
            .map { TimelinePoint(it.first, it.second) }

        // ── Revenue timeline ──
        val revenueTimelineRaw = salonQueryRows(
            """SELECT DATE(p.captured_at), COALESCE(SUM(p.captured_amount_kopecks), 0)
               FROM payments p JOIN bookings b ON p.booking_id = b.id
               WHERE b.salon_master_id = ANY(?1)
                 AND p.captured_at >= ?2 AND p.captured_at < ?3
                 AND p.status = 'CAPTURED'
               GROUP BY DATE(p.captured_at)""",
            ids, period.fromInstant, period.toInstant,
        ).map { (it[0] as java.sql.Date).toLocalDate() to (it[1] as Number).toLong() }
        val revenueTimeline = zeroFilledTimeline(revenueTimelineRaw, period)
            .map { TimelinePoint(it.first, it.second) }

        // ── Per-master breakdown ──
        val masters = masterBreakdown(ids, period.fromInstant, period.toInstant)

        return SalonDashboardDto(
            meta = meta,
            activeMasterCount = activeMasterCount,
            totalBookings = outcome.total,
            completedBookings = outcome.completed,
            completionRate = completionRate(outcome.completed, outcome.cancelledByMaster, outcome.noShow),
            noShowCount = outcome.noShow,
            deltaBookingsPercent = deltaPercent(outcome.total, prevOutcome.total),
            deltaGmvPercent = deltaPercent(gmv, prevGmv),
            gmvKopecks = gmv,
            platformFeeKopecks = platformFee,
            uniqueClients = uniqueClients,
            avgRating = avgRating,
            reviewCount = reviewCount,
            bookingTimeline = bookingTimeline,
            revenueTimeline = revenueTimeline,
            masters = masters,
        )
    }

    fun getMasterDetail(
        salonMasterId: UUID,
        displayName: String,
        period: AnalyticsPeriod,
    ): SalonMasterDetailStatsDto {
        val meta = AnalyticsResponseMeta.from(period)
        val ids = arrayOf(salonMasterId)

        val outcome = bookingOutcome(ids, period.fromInstant, period.toInstant)

        val (gmv, _) = revenue(ids, period.fromInstant, period.toInstant)

        val uniqueClients = salonQueryLong(
            """SELECT COUNT(DISTINCT client_id) FROM bookings
               WHERE salon_master_id = ANY(?1) AND starts_at >= ?2 AND starts_at < ?3""",
            ids, period.fromInstant, period.toInstant,
        )

        val reviewRow = salonQueryNullableRow(
            """SELECT AVG(r.rating), COUNT(r.id)
               FROM reviews r JOIN bookings b ON r.booking_id = b.id
               WHERE b.salon_master_id = ANY(?1) AND b.starts_at >= ?2 AND b.starts_at < ?3""",
            ids, period.fromInstant, period.toInstant,
        )
        val avgRating = (reviewRow?.get(0) as? Number)?.toDouble()
        val reviewCount = (reviewRow?.get(1) as? Number)?.toLong() ?: 0L

        val bookingTimelineRaw = salonQueryRows(
            """SELECT DATE(starts_at AT TIME ZONE 'UTC'), COUNT(*)
               FROM bookings
               WHERE salon_master_id = ANY(?1) AND starts_at >= ?2 AND starts_at < ?3
               GROUP BY DATE(starts_at AT TIME ZONE 'UTC')""",
            ids, period.fromInstant, period.toInstant,
        ).map { (it[0] as java.sql.Date).toLocalDate() to (it[1] as Number).toLong() }
        val bookingTimeline = zeroFilledTimeline(bookingTimelineRaw, period)
            .map { TimelinePoint(it.first, it.second) }

        val revenueTimelineRaw = salonQueryRows(
            """SELECT DATE(p.captured_at), COALESCE(SUM(p.captured_amount_kopecks), 0)
               FROM payments p JOIN bookings b ON p.booking_id = b.id
               WHERE b.salon_master_id = ANY(?1)
                 AND p.captured_at >= ?2 AND p.captured_at < ?3
                 AND p.status = 'CAPTURED'
               GROUP BY DATE(p.captured_at)""",
            ids, period.fromInstant, period.toInstant,
        ).map { (it[0] as java.sql.Date).toLocalDate() to (it[1] as Number).toLong() }
        val revenueTimeline = zeroFilledTimeline(revenueTimelineRaw, period)
            .map { TimelinePoint(it.first, it.second) }

        return SalonMasterDetailStatsDto(
            meta = meta,
            salonMasterId = salonMasterId,
            displayName = displayName,
            totalBookings = outcome.total,
            completedBookings = outcome.completed,
            completionRate = completionRate(outcome.completed, outcome.cancelledByMaster, outcome.noShow),
            gmvKopecks = gmv,
            uniqueClients = uniqueClients,
            avgRating = avgRating,
            reviewCount = reviewCount,
            bookingTimeline = bookingTimeline,
            revenueTimeline = revenueTimeline,
        )
    }

    // ── Private query helpers ────────────────────────────────────────────────────

    private data class BookingOutcomeSummary(
        val total: Long,
        val completed: Long,
        val cancelledByMaster: Long,
        val noShow: Long,
    )

    private fun bookingOutcome(ids: Array<UUID>, from: Instant, to: Instant): BookingOutcomeSummary {
        val row = salonQueryNullableRow(
            """SELECT
                 COUNT(*),
                 COUNT(*) FILTER (WHERE status = 'COMPLETED'),
                 COUNT(*) FILTER (WHERE status = 'CANCELLED' AND cancelled_by = 'MASTER'),
                 COUNT(*) FILTER (WHERE status = 'NO_SHOW')
               FROM bookings
               WHERE salon_master_id = ANY(?1) AND starts_at >= ?2 AND starts_at < ?3""",
            ids, from, to,
        ) ?: return BookingOutcomeSummary(0, 0, 0, 0)

        return BookingOutcomeSummary(
            total = (row[0] as Number).toLong(),
            completed = (row[1] as Number).toLong(),
            cancelledByMaster = (row[2] as Number).toLong(),
            noShow = (row[3] as Number).toLong(),
        )
    }

    private fun revenue(ids: Array<UUID>, from: Instant, to: Instant): Pair<Long, Long> {
        val row = salonQueryNullableRow(
            """SELECT COALESCE(SUM(p.captured_amount_kopecks), 0),
                      COALESCE(SUM(p.platform_fee_kopecks), 0)
               FROM payments p JOIN bookings b ON p.booking_id = b.id
               WHERE b.salon_master_id = ANY(?1)
                 AND p.captured_at >= ?2 AND p.captured_at < ?3
                 AND p.status = 'CAPTURED'""",
            ids, from, to,
        ) ?: return 0L to 0L

        return (row[0] as Number).toLong() to (row[1] as Number).toLong()
    }

    private fun masterBreakdown(
        ids: Array<UUID>,
        from: Instant,
        to: Instant,
    ): List<SalonMasterStatsRow> {
        val rows = em.nativeQueryNullableRows(
            """SELECT sm.id, sm.display_name, sm.avatar_url,
                 COUNT(b.id),
                 COUNT(b.id) FILTER (WHERE b.status = 'COMPLETED'),
                 COUNT(b.id) FILTER (WHERE b.status = 'CANCELLED' AND b.cancelled_by = 'MASTER'),
                 COUNT(b.id) FILTER (WHERE b.status = 'NO_SHOW'),
                 COALESCE(SUM(p.captured_amount_kopecks) FILTER (WHERE p.status = 'CAPTURED'), 0),
                 AVG(r.rating),
                 COUNT(r.id),
                 COUNT(DISTINCT b.client_id)
               FROM salon_masters sm
               LEFT JOIN bookings b ON b.salon_master_id = sm.id
                 AND b.starts_at >= ?2 AND b.starts_at < ?3
               LEFT JOIN payments p ON p.booking_id = b.id
               LEFT JOIN reviews r ON r.booking_id = b.id
               WHERE sm.id = ANY(?1)
               GROUP BY sm.id, sm.display_name, sm.avatar_url
               ORDER BY COALESCE(SUM(p.captured_amount_kopecks) FILTER (WHERE p.status = 'CAPTURED'), 0) DESC,
                        sm.display_name ASC""".trimIndent(),
            ids, from, to,
        )

        return rows.map { row ->
            val completed = (row[4] as Number).toLong()
            val cancelledByMaster = (row[5] as Number).toLong()
            val noShow = (row[6] as Number).toLong()

            SalonMasterStatsRow(
                salonMasterId = row[0] as UUID,
                displayName = (row[1] as? String) ?: "",
                avatarUrl = row[2] as? String,
                totalBookings = (row[3] as Number).toLong(),
                completedBookings = completed,
                completionRate = completionRate(completed, cancelledByMaster, noShow),
                gmvKopecks = (row[7] as Number).toLong(),
                avgRating = (row[8] as? Number)?.toDouble(),
                reviewCount = (row[9] as Number).toLong(),
                uniqueClients = (row[10] as Number).toLong(),
            )
        }
    }

    private fun completionRate(completed: Long, cancelledByMaster: Long, noShow: Long): Double? {
        val denominator = completed + cancelledByMaster + noShow
        return if (denominator < COMPLETION_RATE_MIN_SAMPLE) null
        else completed.toDouble() / denominator * 100
    }

    private fun emptyDashboard(
        meta: AnalyticsResponseMeta,
        activeMasterCount: Int,
        period: AnalyticsPeriod,
    ): SalonDashboardDto {
        val emptyTimeline = zeroFilledTimeline(emptyList(), period)
            .map { TimelinePoint(it.first, it.second) }

        return SalonDashboardDto(
            meta = meta,
            activeMasterCount = activeMasterCount,
            totalBookings = 0,
            completedBookings = 0,
            completionRate = null,
            noShowCount = 0,
            deltaBookingsPercent = null,
            deltaGmvPercent = null,
            gmvKopecks = 0,
            platformFeeKopecks = 0,
            uniqueClients = 0,
            avgRating = null,
            reviewCount = 0,
            bookingTimeline = emptyTimeline,
            revenueTimeline = emptyTimeline,
            masters = emptyList(),
        )
    }

    // ── Array-based query helpers (salon_master_id = ANY(?)) ─────────────────────

    @Suppress("UNCHECKED_CAST")
    private fun salonQueryRows(sql: String, ids: Array<UUID>, from: Instant, to: Instant): List<Array<Any>> {
        val q = em.createNativeQuery(sql.trimIndent())
        q.setParameter(1, ids)
        q.setParameter(2, from)
        q.setParameter(3, to)
        return q.resultList as List<Array<Any>>
    }

    @Suppress("UNCHECKED_CAST")
    private fun salonQueryNullableRow(sql: String, ids: Array<UUID>, from: Instant, to: Instant): Array<Any?>? {
        val q = em.createNativeQuery(sql.trimIndent())
        q.setParameter(1, ids)
        q.setParameter(2, from)
        q.setParameter(3, to)
        val results = q.resultList as List<Array<Any?>>
        return results.firstOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun salonQueryLong(sql: String, ids: Array<UUID>, from: Instant, to: Instant): Long {
        val q = em.createNativeQuery(sql.trimIndent())
        q.setParameter(1, ids)
        q.setParameter(2, from)
        q.setParameter(3, to)
        return (q.singleResult as Number).toLong()
    }
}
