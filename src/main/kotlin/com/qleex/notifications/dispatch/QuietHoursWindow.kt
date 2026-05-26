package com.qleex.notifications.dispatch

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Stage 5 — pure value class for the quiet-hours window check.
 *
 * Caller-supplied `now: Instant` (project convention: never read system
 * time inside the value class — that goes through the injected `Clock`
 * at the service edge). Converts `now` → user tz → LocalTime via
 * [java.time.ZonedDateTime] which transparently handles DST shifts
 * (spring-forward gap, fall-back duplicated hour).
 *
 * Cross-midnight semantics: if `end < start` the window spans midnight
 * (e.g. 22:00-06:00 contains 23:00, 02:00, 05:59 but not 12:00). If
 * `start == end` the window is empty (we treat it as "not within" rather
 * than "always within" — symmetric, safer default; service layer rejects
 * this at write time anyway).
 *
 * Boundary convention: window is `[start, end)` — start inclusive, end
 * exclusive. So 22:00-08:00 includes exactly 22:00 but NOT exactly 08:00.
 */
object QuietHoursWindow {

    /**
     * Returns true iff `now`, interpreted in zone `tz`, falls inside the
     * window `[start, end)`. Handles cross-midnight windows.
     */
    fun isWithinWindow(
        now: Instant,
        start: LocalTime,
        end: LocalTime,
        tz: ZoneId,
    ): Boolean {
        if (start == end) return false
        val nowLocal = now.atZone(tz).toLocalTime()
        return if (start.isBefore(end)) {
            // Same-day window, e.g. 09:00-17:00.
            !nowLocal.isBefore(start) && nowLocal.isBefore(end)
        } else {
            // Cross-midnight, e.g. 22:00-06:00 → "after 22:00 OR before 06:00".
            !nowLocal.isBefore(start) || nowLocal.isBefore(end)
        }
    }
}
