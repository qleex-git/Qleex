package com.qleex.finance

import java.time.Duration
import java.time.Instant

/** Max reporting span — a year + leap-day. Bounds heap/IO of period queries (no unbounded range loads). */
const val MAX_PERIOD_DAYS: Long = 366

/**
 * Guards caller-supplied [from]/[to] before any period query: `to` must be after `from` and the span may
 * not exceed [MAX_PERIOD_DAYS]. Throws [IllegalArgumentException] → 400 (see GlobalExceptionHandler).
 */
fun requireValidPeriod(from: Instant, to: Instant) {
    require(to.isAfter(from)) { "to must be after from" }
    require(Duration.between(from, to).toDays() <= MAX_PERIOD_DAYS) { "Period may not exceed $MAX_PERIOD_DAYS days" }
}
