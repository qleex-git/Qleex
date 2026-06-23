package com.qleex.demand

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Tier 2 #10 «Demand heatmap». Buckets the master's non-cancelled bookings by day-of-week × hour (in
 * the master's timezone) over a trailing window, so they can see when demand peaks and when they sit
 * empty. Rail-independent; reads only the master's own bookings via a dedicated query (no overlap with
 * the income/finmodel analytics).
 */
@Service
class DemandService(
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val clock: Clock,
) {
    companion object {
        const val MAX_BUSIEST = 3
        const val MIN_WINDOW_DAYS = 7
        const val MAX_WINDOW_DAYS = 365
        private val DEFAULT_ZONE = ZoneId.of("Europe/Moscow")
    }

    @Transactional(readOnly = true)
    fun getHeatmap(masterUser: User, windowDays: Int): DemandHeatmapDto {
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id))
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id)
        val zone = runCatching { ZoneId.of(master.timezone) }.getOrDefault(DEFAULT_ZONE)
        val window = windowDays.coerceIn(MIN_WINDOW_DAYS, MAX_WINDOW_DAYS)
        val since = Instant.now(clock).minus(window.toLong(), ChronoUnit.DAYS)

        val starts = bookingRepository.findStartsAtByMasterSince(masterId, since)
        // (dayOfWeek 1-7, hour 0-23) → count, in the master's local time.
        val counts = HashMap<Pair<Int, Int>, Int>()
        for (s in starts) {
            val z = s.atZone(zone)
            counts.merge(z.dayOfWeek.value to z.hour, 1, Int::plus)
        }

        val cells = counts.map { (k, v) -> DemandCell(dayOfWeek = k.first, hour = k.second, count = v) }
        val busiest = cells.sortedByDescending { it.count }.take(MAX_BUSIEST)
        val peakDayOfWeek = counts.entries
            .groupingBy { it.key.first }
            .fold(0) { acc, e -> acc + e.value }
            .maxByOrNull { it.value }?.key

        return DemandHeatmapDto(
            windowDays = window,
            totalBookings = starts.size,
            cells = cells.sortedWith(compareBy({ it.dayOfWeek }, { it.hour })),
            busiest = busiest,
            peakDayOfWeek = peakDayOfWeek,
        )
    }
}
