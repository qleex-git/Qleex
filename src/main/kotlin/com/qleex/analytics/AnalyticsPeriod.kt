package com.qleex.analytics

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Half-open time period [from, to) in UTC for analytics queries.
 * Comparison period is an equal-length window immediately preceding [from].
 */
data class AnalyticsPeriod(
    val from: LocalDate,
    val to: LocalDate,
) {
    init {
        require(!to.isBefore(from)) { "to ($to) must not be before from ($from)" }
        require(!to.isAfter(LocalDate.now(ZoneOffset.UTC).plusDays(1))) { "to ($to) must not be in the future" }
    }

    val fromInstant: Instant = from.atStartOfDay().toInstant(ZoneOffset.UTC)
    val toInstant: Instant = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
    val days: Long = ChronoUnit.DAYS.between(from, to).coerceAtLeast(1)

    val comparisonFrom: LocalDate = from.minusDays(days)
    val comparisonFromInstant: Instant = comparisonFrom.atStartOfDay().toInstant(ZoneOffset.UTC)

    companion object {
        /** Earliest date with reliable analytics data. */
        val ANALYTICS_EPOCH: LocalDate = LocalDate.of(2024, 1, 1)

        fun lastNDays(n: Long): AnalyticsPeriod {
            val to = LocalDate.now(ZoneOffset.UTC)
            val from = to.minusDays(n)
            return AnalyticsPeriod(from, to)
        }

        fun allTime(): AnalyticsPeriod = AnalyticsPeriod(ANALYTICS_EPOCH, LocalDate.now(ZoneOffset.UTC))
    }

    /** Validate against guardrails. Throws IllegalArgumentException if range exceeds max. */
    fun validated(props: QueryGuardrailProperties): AnalyticsPeriod {
        require(days <= props.maxRangeDays) {
            "Period of $days days exceeds maximum allowed range of ${props.maxRangeDays} days"
        }
        return this
    }
}

fun deltaPercent(current: Long, previous: Long): Double? {
    if (previous == 0L) return null
    return (current - previous).toDouble() / previous * 100
}

fun deltaAbsolute(current: Double, previous: Double): Double? {
    if (previous == 0.0) return null
    return current - previous
}
