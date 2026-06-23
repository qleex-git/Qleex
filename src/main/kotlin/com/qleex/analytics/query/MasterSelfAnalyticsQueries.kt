package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.BookingOutcomeAggregator
import com.qleex.analytics.deltaAbsolute
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.DayCount
import com.qleex.analytics.dto.HourCount
import com.qleex.analytics.dto.MasterDashboardDto
import com.qleex.analytics.dto.MasterOccupancyDto
import com.qleex.analytics.dto.MasterPeakTimesDto
import com.qleex.analytics.dto.MasterServiceBreakdownDto
import com.qleex.analytics.dto.ServiceBreakdownItem
import com.qleex.analytics.dto.TimelinePoint
import com.qleex.analytics.dto.WorkloadState
import com.qleex.analytics.nativeQueryNullableRows
import com.qleex.analytics.nativeQueryRows
import com.qleex.masters.repository.MasterScheduleRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.UUID

@Component
class MasterSelfAnalyticsQueries(
    em: EntityManager,
    private val outcomeAggregator: BookingOutcomeAggregator,
    private val incomeQueries: com.qleex.bookings.MasterIncomeQueries,
    private val scheduleRepository: MasterScheduleRepository,
) : AnalyticsQuerySupport(em) {

    @Transactional(readOnly = true)
    fun getDashboard(masterId: UUID, period: AnalyticsPeriod): MasterDashboardDto {
        val meta = AnalyticsResponseMeta.from(period)

        // Booking outcomes
        val outcome = outcomeAggregator.aggregate(period, masterIdFilter = masterId)
        val prevOutcome = outcomeAggregator.aggregate(
            AnalyticsPeriod(period.comparisonFrom, period.from.minusDays(1)),
            masterIdFilter = masterId,
        )

        // Revenue — REALIZED INCOME (offline-safe, per-booking blend), NOT payments-only GMV.
        // Fixes the ₽0 dashboard when app.payments.enabled is off: a completed booking is counted
        // from its captured payment if one exists, else from its price snapshot net of discount.
        // This also feeds margin (marginKopecks = gmv − COGS), so margin becomes income − расходники.
        val prevPeriod = AnalyticsPeriod(period.comparisonFrom, period.from.minusDays(1))
        val gmv = incomeQueries.incomeKopecks(masterId, period.fromInstant, period.toInstant)
        val prevGmv = incomeQueries.incomeKopecks(masterId, prevPeriod.fromInstant, prevPeriod.toInstant)
        // Retail product-sale revenue — a separate line from service gmv (does not feed margin).
        val retailIncome = incomeQueries.retailIncomeKopecks(masterId, period.fromInstant, period.toInstant)

        // #11 — material cost (COGS) consumed over the period (by consumed_at). 0 when inventory is
        // off (no consumption rows); margin = gmv − COGS is derived in the DTO.
        val materialCost = queryLong(
            "SELECT COALESCE(SUM(material_cost_kopecks), 0) FROM material_consumptions " +
                "WHERE master_id = ?1 AND consumed_at >= ?2 AND consumed_at < ?3",
            masterId, period.fromInstant, period.toInstant,
        )

        // Unique clients (period, by starts_at)
        val uniqueClients = queryLong(
            "SELECT COUNT(DISTINCT client_id) FROM bookings WHERE master_id = ?1 AND starts_at >= ?2 AND starts_at < ?3",
            masterId, period.fromInstant, period.toInstant,
        )

        // Repeat client rate (lifetime)
        val repeatRate = queryDoubleOrNull(
            """SELECT COUNT(*) FILTER(WHERE cnt >= 2) * 100.0 / NULLIF(COUNT(*), 0)
               FROM (SELECT client_id, COUNT(*) cnt FROM bookings
                     WHERE master_id = ?1 AND status = 'COMPLETED' GROUP BY client_id) sub""".trimIndent(),
            masterId,
        )

        // Reviews (for bookings in period by starts_at)
        val avgRating = queryDoubleOrNull(
            """SELECT AVG(r.rating) FROM reviews r JOIN bookings b ON r.booking_id = b.id
               WHERE b.master_id = ?1 AND b.starts_at >= ?2 AND b.starts_at < ?3""".trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        )
        val reviewCount = queryLong(
            """SELECT COUNT(*) FROM reviews r JOIN bookings b ON r.booking_id = b.id
               WHERE b.master_id = ?1 AND b.starts_at >= ?2 AND b.starts_at < ?3""".trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        )
        val prevAvgRating = queryDoubleOrNull(
            """SELECT AVG(r.rating) FROM reviews r JOIN bookings b ON r.booking_id = b.id
               WHERE b.master_id = ?1 AND b.starts_at >= ?2 AND b.starts_at < ?3""".trimIndent(),
            masterId, period.comparisonFromInstant, period.fromInstant,
        )

        // Booking timeline (by starts_at)
        val bookingTimelineRaw = em.nativeQueryRows(
            """SELECT DATE(starts_at AT TIME ZONE 'UTC'), COUNT(*)
               FROM bookings WHERE master_id = ?1 AND starts_at >= ?2 AND starts_at < ?3
               GROUP BY DATE(starts_at AT TIME ZONE 'UTC')""".trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        ).map { (it[0] as java.time.LocalDate) to (it[1] as Number).toLong() }
        val bookingTimeline = zeroFilledTimeline(bookingTimelineRaw, period).map { TimelinePoint(it.first, it.second) }

        // Revenue timeline — realized income by completed_at (UTC day, aligns with bookingTimeline),
        // offline-safe per-booking blend (same definition as gmv above).
        val revenueTimelineRaw = incomeQueries.incomeByDay(masterId, period.fromInstant, period.toInstant)
            .map { it.date to it.incomeKopecks }
        val revenueTimeline = zeroFilledTimeline(revenueTimelineRaw, period).map { TimelinePoint(it.first, it.second) }

        return MasterDashboardDto(
            meta = meta,
            totalBookings = outcome.total,
            completedBookings = outcome.completed,
            completionRate = outcome.completionRate,
            deltaBookings = deltaPercent(outcome.total, prevOutcome.total),
            deltaCompletionRate = if (outcome.completionRate != null && prevOutcome.completionRate != null)
                deltaAbsolute(outcome.completionRate!!, prevOutcome.completionRate!!) else null,
            gmvKopecks = gmv,
            deltaGmvPercent = deltaPercent(gmv, prevGmv),
            materialCostKopecks = materialCost, // marginKopecks = gmv − COGS (DTO default)
            retailIncomeKopecks = retailIncome,
            uniqueClients = uniqueClients,
            avgRating = avgRating,
            reviewCount = reviewCount,
            deltaAvgRating = if (avgRating != null && prevAvgRating != null)
                deltaAbsolute(avgRating, prevAvgRating) else null,
            bookingTimeline = bookingTimeline,
            revenueTimeline = revenueTimeline,
            lifetimeRepeatClientRate = repeatRate,
        )
    }

    @Transactional(readOnly = true)
    fun getServiceBreakdown(masterId: UUID, period: AnalyticsPeriod): MasterServiceBreakdownDto {
        val meta = AnalyticsResponseMeta.from(period)

        val rows = em.nativeQueryNullableRows(
            // payments is UNIQUE(booking_id, role) — a booking can have several captured rows
            // (deposit + tip), so COUNT(b.id) over-counts via join fan-out; COUNT(DISTINCT) fixes
            // the counts. reviews is UNIQUE(booking_id) so it cannot fan out.
            """SELECT ms.id, ms.name,
                 COUNT(DISTINCT b.id) AS bookings,
                 COUNT(DISTINCT b.id) FILTER(WHERE b.status = 'COMPLETED') AS completed,
                 COUNT(DISTINCT b.id) FILTER(WHERE b.status = 'CANCELLED') AS cancelled,
                 COALESCE(SUM(p.captured_amount_kopecks), 0) AS revenue,
                 AVG(r.rating) AS avg_rating
               FROM master_services ms
               LEFT JOIN bookings b ON b.service_id = ms.id AND b.starts_at >= ?2 AND b.starts_at < ?3
               LEFT JOIN payments p ON p.booking_id = b.id AND p.status = 'CAPTURED' AND p.role = 'DEPOSIT'
               LEFT JOIN reviews r ON r.booking_id = b.id
               WHERE ms.master_id = ?1
               GROUP BY ms.id, ms.name
               ORDER BY revenue DESC, ms.id ASC""".trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        )

        // #11 — per-service material cost (COGS) over the period. A SEPARATE query (not a join into
        // the breakdown above) so multiple consumption rows per service don't fan out against the
        // payments/reviews joins; merged by serviceId in Kotlin.
        val materialCostByService: Map<UUID, Long> = em.nativeQueryRows(
            """SELECT service_id, COALESCE(SUM(material_cost_kopecks), 0)
               FROM material_consumptions
               WHERE master_id = ?1 AND service_id IS NOT NULL AND consumed_at >= ?2 AND consumed_at < ?3
               GROUP BY service_id""".trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        ).associate { (it[0] as UUID) to (it[1] as Number).toLong() }

        // Per-service REALIZED INCOME (offline-safe per-booking blend, by completed_at) — replaces the
        // payments-only `revenue` column above so per-service revenue is non-zero without payments and
        // margin (income − COGS) is correct. The SQL ORDER BY revenue is now stale → re-sort in Kotlin.
        val incomeByService = incomeQueries.incomeByService(masterId, period.fromInstant, period.toInstant)

        val services = rows.map { row ->
            val serviceId = row[0] as UUID
            val bookings = (row[2] as Number).toLong()
            val completed = (row[3] as Number).toLong()
            val cancelled = (row[4] as Number).toLong()
            ServiceBreakdownItem(
                serviceId = serviceId,
                name = (row[1] as? String) ?: "Unknown",
                bookings = bookings,
                completed = completed,
                cancelled = cancelled,
                revenueKopecks = incomeByService[serviceId] ?: 0L,
                materialCostKopecks = materialCostByService[serviceId] ?: 0L, // marginKopecks derived in DTO
                avgRating = (row[6] as? Number)?.toDouble(),
                completionRate = safePercent(completed, completed + cancelled, minSample = 5),
            )
        }.sortedWith(compareByDescending<ServiceBreakdownItem> { it.revenueKopecks }.thenBy { it.serviceId })

        return MasterServiceBreakdownDto(meta = meta, services = services)
    }

    @Transactional(readOnly = true)
    fun getPeakTimes(masterId: UUID, period: AnalyticsPeriod): MasterPeakTimesDto {
        val meta = AnalyticsResponseMeta.from(period)

        val hours = em.nativeQueryRows(
            """SELECT EXTRACT(HOUR FROM b.starts_at AT TIME ZONE mp.timezone)::INT AS hour, COUNT(*)
               FROM bookings b JOIN master_profiles mp ON mp.id = b.master_id
               WHERE b.master_id = ?1 AND b.status != 'CANCELLED' AND b.starts_at >= ?2 AND b.starts_at < ?3
               GROUP BY hour ORDER BY count DESC""".trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        ).map { HourCount((it[0] as Number).toInt(), (it[1] as Number).toLong()) }

        val dayNames = listOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")
        val days = em.nativeQueryRows(
            """SELECT EXTRACT(DOW FROM b.starts_at AT TIME ZONE mp.timezone)::INT AS dow, COUNT(*)
               FROM bookings b JOIN master_profiles mp ON mp.id = b.master_id
               WHERE b.master_id = ?1 AND b.status != 'CANCELLED' AND b.starts_at >= ?2 AND b.starts_at < ?3
               GROUP BY dow ORDER BY count DESC""".trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        ).map { DayCount(dayNames[(it[0] as Number).toInt()], (it[1] as Number).toLong()) }

        return MasterPeakTimesDto(meta = meta, peakHours = hours, peakDays = days)
    }

    /**
     * Occupancy / загрузка: booked vs available working time over the period, plus a percentage-point
     * MoM delta. Available minutes = each weekly schedule block × the number of matching weekdays in the
     * period (UTC dates, consistent with the salon occupancy approximation); booked = non-cancelled
     * booking durations by `starts_at`. Percent is null when the master has no schedule.
     */
    @Transactional(readOnly = true)
    fun getOccupancy(masterId: UUID, period: AnalyticsPeriod): MasterOccupancyDto {
        val meta = AnalyticsResponseMeta.from(period)
        val cur = occupancyRaw(masterId, period)
        val prev = occupancyRaw(masterId, AnalyticsPeriod(period.comparisonFrom, period.from.minusDays(1)))
        val deltaPoints = if (cur.third != null && prev.third != null) deltaAbsolute(cur.third!!, prev.third!!) else null
        return MasterOccupancyDto(
            meta = meta,
            availableMinutes = cur.first,
            bookedMinutes = cur.second,
            occupancyPercent = cur.third,
            workloadState = WorkloadState.from(cur.third),
            deltaOccupancyPoints = deltaPoints,
        )
    }

    /** (availableMinutes, bookedMinutes, occupancyPercent?) for one period. */
    private fun occupancyRaw(masterId: UUID, period: AnalyticsPeriod): Triple<Long, Long, Double?> {
        // Weekday counts over [from, to] inclusive — mirrors the booked window [fromInstant, toInstant).
        val weekdayCounts = HashMap<String, Long>()
        var d = period.from
        while (!d.isAfter(period.to)) {
            weekdayCounts[d.dayOfWeek.name] = (weekdayCounts[d.dayOfWeek.name] ?: 0) + 1
            d = d.plusDays(1)
        }
        val availableMinutes = scheduleRepository.findAllByMasterId(masterId).sumOf { block ->
            val mins = Duration.between(block.startTime, block.endTime).toMinutes().coerceAtLeast(0)
            mins * (weekdayCounts[block.dayOfWeek.name] ?: 0)
        }
        val bookedMinutes = queryLong(
            "SELECT COALESCE(SUM(EXTRACT(EPOCH FROM (ends_at - starts_at)) / 60), 0) FROM bookings " +
                "WHERE master_id = ?1 AND status != 'CANCELLED' AND starts_at >= ?2 AND starts_at < ?3",
            masterId, period.fromInstant, period.toInstant,
        )
        val percent = if (availableMinutes > 0) bookedMinutes.toDouble() / availableMinutes * 100 else null
        return Triple(availableMinutes, bookedMinutes, percent)
    }
}
