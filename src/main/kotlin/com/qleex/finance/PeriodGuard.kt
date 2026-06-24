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
    // Compare in seconds, not toDays(): toDays() floors, so a 366d-23h span would slip past a
    // `toDays() <= 366` check and load an extra calendar day beyond the documented maximum.
    require(Duration.between(from, to).toSeconds() <= MAX_PERIOD_DAYS * 86_400L) {
        "Period may not exceed $MAX_PERIOD_DAYS days"
    }
}
