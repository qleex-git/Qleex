package com.qleex.salons

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.DayCount
import com.qleex.analytics.dto.HourCount
import com.qleex.analytics.dto.ServiceBreakdownItem
import com.qleex.analytics.dto.TimelinePoint
import com.qleex.analytics.nativeQueryNullableRows
import com.qleex.analytics.query.AnalyticsQuerySupport
import com.qleex.salons.dto.MasterOccupancyRow
import com.qleex.salons.dto.SalonClientMixDto
import com.qleex.salons.dto.SalonDashboardDto
import com.qleex.salons.dto.SalonMasterDetailStatsDto
import com.qleex.salons.dto.SalonMasterStatsRow
import com.qleex.salons.dto.SalonOccupancyDto
import com.qleex.salons.dto.SalonPeakTimesDto
import com.qleex.salons.dto.SalonServiceBreakdownDto
import com.qleex.salons.dto.WorkloadState
import com.qleex.salons.repository.SalonMasterRepository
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
class SalonAnalyticsQueries(
    em: EntityManager,
    private val salonMasterRepository: SalonMasterRepository,
) : AnalyticsQuerySupport(em) {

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
            """SELECT DATE(p.captured_at AT TIME ZONE 'UTC'), COALESCE(SUM(p.captured_amount_kopecks), 0)
               FROM payments p JOIN bookings b ON p.booking_id = b.id
               WHERE b.salon_master_id = ANY(?1)
                 AND p.captured_at >= ?2 AND p.captured_at < ?3
                 AND p.status = 'CAPTURED'
               GROUP BY DATE(p.captured_at AT TIME ZONE 'UTC')""",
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
            """SELECT DATE(p.captured_at AT TIME ZONE 'UTC'), COALESCE(SUM(p.captured_amount_kopecks), 0)
               FROM payments p JOIN bookings b ON p.booking_id = b.id
               WHERE b.salon_master_id = ANY(?1)
                 AND p.captured_at >= ?2 AND p.captured_at < ?3
                 AND p.status = 'CAPTURED'
               GROUP BY DATE(p.captured_at AT TIME ZONE 'UTC')""",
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

    // ── Service Breakdown ──────────────────────────────────────────────────────

    fun getServiceBreakdown(
        salonMasterIds: List<UUID>,
        ownerTimezone: String,
        period: AnalyticsPeriod,
    ): SalonServiceBreakdownDto {
        val meta = AnalyticsResponseMeta.from(period)
        if (salonMasterIds.isEmpty()) return SalonServiceBreakdownDto(meta, emptyList())

        val ids = salonMasterIds.toTypedArray()
        val rows = em.nativeQueryNullableRows(
            """SELECT b.service_id, ms.name,
                 COUNT(b.id),
                 COUNT(b.id) FILTER (WHERE b.status = 'COMPLETED'),
                 COUNT(b.id) FILTER (WHERE b.status = 'CANCELLED'),
                 COUNT(b.id) FILTER (WHERE b.status = 'NO_SHOW'),
                 COALESCE(SUM(p.captured_amount_kopecks) FILTER (WHERE p.status = 'CAPTURED'), 0),
                 AVG(r.rating)
               FROM bookings b
               JOIN master_services ms ON ms.id = b.service_id
               LEFT JOIN payments p ON p.booking_id = b.id
               LEFT JOIN reviews r ON r.booking_id = b.id
               WHERE b.salon_master_id = ANY(?1) AND b.starts_at >= ?2 AND b.starts_at < ?3
               GROUP BY b.service_id, ms.name
               ORDER BY COALESCE(SUM(p.captured_amount_kopecks) FILTER (WHERE p.status = 'CAPTURED'), 0) DESC""".trimIndent(),
            ids, period.fromInstant, period.toInstant,
        )

        val services = rows.map { row ->
            val bookings = (row[2] as Number).toLong()
            val completed = (row[3] as Number).toLong()
            val cancelled = (row[4] as Number).toLong()
            val noShow = (row[5] as Number).toLong()
            ServiceBreakdownItem(
                serviceId = row[0] as UUID,
                name = (row[1] as? String) ?: "Unknown",
                bookings = bookings,
                completed = completed,
                cancelled = cancelled,
                revenueKopecks = (row[6] as Number).toLong(),
                avgRating = (row[7] as? Number)?.toDouble(),
                completionRate = safePercent(completed, completed + cancelled + noShow, minSample = 5),
            )
        }

        return SalonServiceBreakdownDto(meta, services)
    }

    // ── Peak Times ──────────────────────────────────────────────────────────

    fun getPeakTimes(
        salonMasterIds: List<UUID>,
        ownerTimezone: String,
        period: AnalyticsPeriod,
    ): SalonPeakTimesDto {
        val meta = AnalyticsResponseMeta.from(period)
        if (salonMasterIds.isEmpty()) return SalonPeakTimesDto(meta, emptyList(), emptyList())

        // M9 — Normalise the timezone identifier via java.time.ZoneId allow-list
        // before passing it to PostgreSQL. JPA parameter substitution already
        // prevents classical SQL injection, but an unrecognised zone string
        // gives an error back from PG whose message contains the raw input —
        // log injection / observability noise vector. ZoneId.of() throws
        // DateTimeException on invalid input; caught and fall back to UTC,
        // which always works and is a safe default for "I don't know the
        // owner's timezone" cases.
        val safeTz = safeZoneId(ownerTimezone)

        val ids = salonMasterIds.toTypedArray()
        val hours = salonQueryRowsTz(
            """SELECT EXTRACT(HOUR FROM b.starts_at AT TIME ZONE ?4)::INT AS hour, COUNT(*)
               FROM bookings b
               WHERE b.salon_master_id = ANY(?1) AND b.status != 'CANCELLED'
                 AND b.starts_at >= ?2 AND b.starts_at < ?3
               GROUP BY hour ORDER BY count DESC""",
            ids, period.fromInstant, period.toInstant, safeTz,
        ).map { HourCount((it[0] as Number).toInt(), (it[1] as Number).toLong()) }

        val dayNames = listOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")
        val days = salonQueryRowsTz(
            """SELECT EXTRACT(DOW FROM b.starts_at AT TIME ZONE ?4)::INT AS dow, COUNT(*)
               FROM bookings b
               WHERE b.salon_master_id = ANY(?1) AND b.status != 'CANCELLED'
                 AND b.starts_at >= ?2 AND b.starts_at < ?3
               GROUP BY dow ORDER BY count DESC""",
            ids, period.fromInstant, period.toInstant, safeTz,
        ).map { DayCount(dayNames[(it[0] as Number).toInt()], (it[1] as Number).toLong()) }

        return SalonPeakTimesDto(meta, hours, days)
    }

    /**
     * M9 — Return a PostgreSQL-safe timezone identifier. Routes the input
     * through `java.time.ZoneId.of()` which validates against the bundled
     * IANA tzdata; on failure (typo, attacker-controlled input, legacy
     * BC-prefix variants PG rejects), falls back to UTC rather than letting
     * a malformed string reach `AT TIME ZONE`.
     */
    private fun safeZoneId(input: String): String = try {
        java.time.ZoneId.of(input).id
    } catch (_: java.time.DateTimeException) {
        "UTC"
    }

    // ── Client Mix ──────────────────────────────────────────────────────────

    fun getClientMix(
        salonMasterIds: List<UUID>,
        period: AnalyticsPeriod,
    ): SalonClientMixDto {
        val meta = AnalyticsResponseMeta.from(period)
        if (salonMasterIds.isEmpty()) {
            return SalonClientMixDto(meta, 0, 0, 0, 0, 0, null)
        }

        val ids = salonMasterIds.toTypedArray()

        // Get distinct clients with completed bookings in period + their total completed count (all time)
        @Suppress("UNCHECKED_CAST")
        val rows = em.createNativeQuery(
            """SELECT sub.client_id, sub.total_completed, sub.last_visit
               FROM (
                 SELECT b.client_id,
                        COUNT(*) FILTER (WHERE b.status = 'COMPLETED') AS total_completed,
                        MAX(b.starts_at) FILTER (WHERE b.status = 'COMPLETED') AS last_visit
                 FROM bookings b
                 WHERE b.salon_master_id = ANY(?1) AND b.status = 'COMPLETED'
                 GROUP BY b.client_id
               ) sub
               WHERE sub.client_id IN (
                 SELECT DISTINCT b2.client_id FROM bookings b2
                 WHERE b2.salon_master_id = ANY(?1) AND b2.status = 'COMPLETED'
                   AND b2.starts_at >= ?2 AND b2.starts_at < ?3
               )""".trimIndent(),
        ).apply {
            setParameter(1, ids)
            setParameter(2, period.fromInstant)
            setParameter(3, period.toInstant)
        }.resultList as List<Array<Any?>>

        var newClients = 0L
        var returning = 0L
        var loyal = 0L
        var lapsed = 0L
        val now = Instant.now()
        val lapsedThreshold = 60L

        for (row in rows) {
            val totalCompleted = (row[1] as Number).toLong()
            val lastVisit = row[2] as? Instant

            val daysSinceLast = lastVisit?.let {
                java.time.temporal.ChronoUnit.DAYS.between(it, now)
            }

            if (daysSinceLast != null && daysSinceLast >= lapsedThreshold) {
                lapsed++
            } else {
                when {
                    totalCompleted <= 1 -> newClients++
                    totalCompleted in 2..3 -> returning++
                    else -> loyal++
                }
            }
        }

        val totalClients = newClients + returning + loyal + lapsed

        // Repeat rate: clients with 2+ visits in current period / total clients in period
        val clientsWithRepeatInPeriod = salonQueryLong(
            """SELECT COUNT(*) FROM (
                 SELECT b.client_id FROM bookings b
                 WHERE b.salon_master_id = ANY(?1) AND b.status = 'COMPLETED'
                   AND b.starts_at >= ?2 AND b.starts_at < ?3
                 GROUP BY b.client_id HAVING COUNT(*) >= 2
               ) sub""",
            ids, period.fromInstant, period.toInstant,
        )
        val repeatRate = if (totalClients > 0) clientsWithRepeatInPeriod.toDouble() / totalClients * 100 else null

        return SalonClientMixDto(meta, newClients, returning, loyal, lapsed, totalClients, repeatRate)
    }

    // ── Occupancy ───────────────────────────────────────────────────────────

    fun getOccupancy(
        salonMasterIds: List<UUID>,
        period: AnalyticsPeriod,
    ): SalonOccupancyDto {
        val meta = AnalyticsResponseMeta.from(period)
        if (salonMasterIds.isEmpty()) return SalonOccupancyDto(meta, null, emptyList())

        val ids = salonMasterIds.toTypedArray()

        // Per-master available minutes from schedule × days in period
        // Simple approximation: schedule hours × number of matching weekdays in period
        @Suppress("UNCHECKED_CAST")
        val scheduleRows = em.createNativeQuery(
            """SELECT sms.salon_master_id, sm.display_name,
                      SUM(EXTRACT(EPOCH FROM (sms.end_time - sms.start_time)) / 60) AS daily_minutes,
                      sms.day_of_week
               FROM salon_master_schedules sms
               JOIN salon_masters sm ON sm.id = sms.salon_master_id
               WHERE sms.salon_master_id = ANY(?1)
               GROUP BY sms.salon_master_id, sm.display_name, sms.day_of_week""".trimIndent(),
        ).apply { setParameter(1, ids) }.resultList as List<Array<Any?>>

        // Count weekdays in period
        val daysInPeriod = period.days
        val periodStart = period.from
        val weekdayCounts = mutableMapOf<String, Long>()
        var d = periodStart
        while (!d.isAfter(period.to)) {
            val dow = d.dayOfWeek.name
            weekdayCounts[dow] = (weekdayCounts[dow] ?: 0) + 1
            d = d.plusDays(1)
        }

        // Build available minutes per master
        data class MasterScheduleInfo(val displayName: String, var availableMinutes: Long = 0)
        val masterInfo = mutableMapOf<UUID, MasterScheduleInfo>()
        for (row in scheduleRows) {
            val smId = row[0] as UUID
            val name = (row[1] as? String) ?: ""
            val dailyMinutes = (row[2] as Number).toLong()
            val dow = (row[3] as String)
            val daysCount = weekdayCounts[dow] ?: 0
            val info = masterInfo.getOrPut(smId) { MasterScheduleInfo(name) }
            info.availableMinutes += dailyMinutes * daysCount
        }

        // Per-master booked minutes
        @Suppress("UNCHECKED_CAST")
        val bookedRows = em.createNativeQuery(
            """SELECT b.salon_master_id,
                      COALESCE(SUM(EXTRACT(EPOCH FROM (b.ends_at - b.starts_at)) / 60), 0)
               FROM bookings b
               WHERE b.salon_master_id = ANY(?1) AND b.status != 'CANCELLED'
                 AND b.starts_at >= ?2 AND b.starts_at < ?3
               GROUP BY b.salon_master_id""".trimIndent(),
        ).apply {
            setParameter(1, ids)
            setParameter(2, period.fromInstant)
            setParameter(3, period.toInstant)
        }.resultList as List<Array<Any?>>

        val bookedMap = bookedRows.associate {
            (it[0] as UUID) to (it[1] as Number).toLong()
        }

        // Subtract vacation days from available minutes per master
        val salonMasters = salonMasterRepository.findAllById(salonMasterIds)
        for (sm in salonMasters) {
            val vStart = sm.vacationStart ?: continue
            val vEnd = sm.vacationEnd ?: continue
            val info = masterInfo[sm.id] ?: continue
            // Count vacation days that overlap with the period
            val overlapStart = maxOf(vStart, periodStart)
            val overlapEnd = minOf(vEnd, period.to)
            if (!overlapStart.isAfter(overlapEnd)) {
                var vacDay = overlapStart
                while (!vacDay.isAfter(overlapEnd)) {
                    val dow = vacDay.dayOfWeek.name
                    // Find daily minutes for this weekday from schedule
                    val dailyMin = scheduleRows
                        .filter { (it[0] as UUID) == sm.id && (it[3] as String) == dow }
                        .sumOf { (it[2] as Number).toLong() }
                    info.availableMinutes = maxOf(0, info.availableMinutes - dailyMin)
                    vacDay = vacDay.plusDays(1)
                }
            }
        }

        // Also include masters with no schedule but in the salon
        for (smId in salonMasterIds) {
            masterInfo.putIfAbsent(smId, MasterScheduleInfo(""))
        }

        val masterRows = masterInfo.map { (smId, info) ->
            val booked = bookedMap[smId] ?: 0
            val pct = if (info.availableMinutes > 0) booked.toDouble() / info.availableMinutes * 100 else null
            MasterOccupancyRow(
                salonMasterId = smId,
                displayName = info.displayName,
                availableMinutes = info.availableMinutes,
                bookedMinutes = booked,
                occupancyPercent = pct,
                workloadState = WorkloadState.from(pct),
            )
        }.sortedByDescending { it.occupancyPercent ?: 0.0 }

        val totalAvailable = masterRows.sumOf { it.availableMinutes }
        val totalBooked = masterRows.sumOf { it.bookedMinutes }
        val salonPct = if (totalAvailable > 0) totalBooked.toDouble() / totalAvailable * 100 else null

        return SalonOccupancyDto(meta, salonPct, masterRows)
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

    @Suppress("UNCHECKED_CAST")
    private fun salonQueryRowsTz(sql: String, ids: Array<UUID>, from: Instant, to: Instant, timezone: String): List<Array<Any>> {
        val q = em.createNativeQuery(sql.trimIndent())
        q.setParameter(1, ids)
        q.setParameter(2, from)
        q.setParameter(3, to)
        q.setParameter(4, timezone)
        return q.resultList as List<Array<Any>>
    }
}
