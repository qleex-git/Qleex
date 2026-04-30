package com.qleex.bookings

import com.qleex.bookings.dto.SlotDto
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Slot scoring for smart recommendation engine.
 * Gap score measures how well a candidate slot fits between existing bookings.
 * Lower gap score = better fit (less idle time around the slot).
 */
object SlotScoring {

    /** Minimum usable gap in minutes. Gaps smaller than this are "fragments" — penalized. */
    private const val MIN_USABLE_GAP_MINUTES = 15L

    /** Penalty for creating an unusable fragment (gap < 15 min that can't fit another booking). */
    private const val FRAGMENT_PENALTY = 50

    data class ScoredSlot(
        val slot: SlotDto,
        val gapScore: Int,
        val recommendationReason: String? = null,
    )

    /**
     * Compute gap score for a candidate slot.
     * Score 0 = slot is adjacent to existing booking on both sides (perfect fit).
     * Higher score = more idle time around the slot.
     * Fragment penalty: if slot creates a gap < 15 min that's unusable.
     */
    fun computeGapScore(
        candidateStart: Instant,
        candidateEnd: Instant,
        existingBookings: List<SlotEngine.BookingSlice>,
        bufferSeconds: Long,
        windowStart: Instant,
        windowEnd: Instant,
    ): Int {
        if (existingBookings.isEmpty()) return 100 // No bookings = maximum gap (neutral)

        val bufferedEnd = candidateEnd.plusSeconds(bufferSeconds)

        // Find nearest booking before and after
        val before = existingBookings
            .filter { it.endsAt.plusSeconds(bufferSeconds) <= candidateStart }
            .maxByOrNull { it.endsAt }

        val after = existingBookings
            .filter { it.startsAt >= bufferedEnd }
            .minByOrNull { it.startsAt }

        // Gap before: from end of previous booking (or window start) to candidate start
        val gapBeforeEnd = before?.endsAt?.plusSeconds(bufferSeconds) ?: windowStart
        val gapBeforeMinutes = ChronoUnit.MINUTES.between(gapBeforeEnd, candidateStart).coerceAtLeast(0)

        // Gap after: from candidate end (+ buffer) to start of next booking (or window end)
        val gapAfterStart = after?.startsAt ?: windowEnd
        val gapAfterMinutes = ChronoUnit.MINUTES.between(bufferedEnd, gapAfterStart).coerceAtLeast(0)

        var score = (gapBeforeMinutes + gapAfterMinutes).toInt()

        // Fragment penalty: if remaining gap is > 0 but < MIN_USABLE_GAP_MINUTES
        if (gapBeforeMinutes in 1..<MIN_USABLE_GAP_MINUTES) score += FRAGMENT_PENALTY
        if (gapAfterMinutes in 1..<MIN_USABLE_GAP_MINUTES) score += FRAGMENT_PENALTY

        return score
    }

    /**
     * Compute weighted final score for recommendation ranking.
     * Lower = better.
     */
    fun computeFinalScore(
        timeMinutesFromNow: Long,
        gapScore: Int,
        workloadPercent: Double?,
        // *Kopecks fields are Long-everywhere per project convention
        // (kopecks values can exceed Int.MAX_VALUE = ~21 475 RUB).
        priceKopecks: Long,
        cheapestPriceKopecks: Long,
    ): Double {
        val timeNorm = (timeMinutesFromNow.coerceIn(0, 1440) / 1440.0) * 100  // 0-100
        val gapNorm = gapScore.coerceIn(0, 200).toDouble() / 2.0              // 0-100
        val workloadNorm = workloadPercent ?: 50.0                             // 0-100
        val priceNorm = if (cheapestPriceKopecks > 0L)
            ((priceKopecks - cheapestPriceKopecks).toDouble() / cheapestPriceKopecks * 100).coerceIn(0.0, 100.0)
        else 0.0

        return timeNorm * 0.4 + workloadNorm * 0.3 + gapNorm * 0.2 + priceNorm * 0.1
    }

    /**
     * Determine the dominant reason for this slot's ranking.
     */
    fun determineReason(
        timeMinutesFromNow: Long,
        gapScore: Int,
        workloadPercent: Double?,
    ): String? {
        val wl = workloadPercent ?: 50.0
        return when {
            timeMinutesFromNow <= 60 -> "Ближайшее"
            gapScore <= 5 -> "Без пауз"
            wl < 40 -> "Свободный мастер"
            else -> null
        }
    }
}
