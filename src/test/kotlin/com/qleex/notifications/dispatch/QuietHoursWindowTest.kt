package com.qleex.notifications.dispatch

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class QuietHoursWindowTest {

    private val moscow = ZoneId.of("Europe/Moscow")
    private val newYork = ZoneId.of("America/New_York")

    private fun moscowLocal(date: String, time: String): Instant =
        ZonedDateTime.parse("${date}T$time+03:00[Europe/Moscow]").toInstant()

    // ── Same-day window ──────────────────────────────────────────────────

    @Test
    fun `same-day 09-17 contains 12-00`() {
        val now = moscowLocal("2026-05-26", "12:00:00")
        assertTrue(QuietHoursWindow.isWithinWindow(now, LocalTime.of(9, 0), LocalTime.of(17, 0), moscow))
    }

    @Test
    fun `same-day 09-17 does not contain 08-59`() {
        val now = moscowLocal("2026-05-26", "08:59:59")
        assertFalse(QuietHoursWindow.isWithinWindow(now, LocalTime.of(9, 0), LocalTime.of(17, 0), moscow))
    }

    @Test
    fun `same-day boundary - start is inclusive`() {
        val now = moscowLocal("2026-05-26", "09:00:00")
        assertTrue(QuietHoursWindow.isWithinWindow(now, LocalTime.of(9, 0), LocalTime.of(17, 0), moscow))
    }

    @Test
    fun `same-day boundary - end is exclusive`() {
        val now = moscowLocal("2026-05-26", "17:00:00")
        assertFalse(QuietHoursWindow.isWithinWindow(now, LocalTime.of(9, 0), LocalTime.of(17, 0), moscow))
    }

    // ── Cross-midnight window ────────────────────────────────────────────

    @Test
    fun `cross-midnight 22-06 contains 02-00`() {
        val now = moscowLocal("2026-05-27", "02:00:00")
        assertTrue(QuietHoursWindow.isWithinWindow(now, LocalTime.of(22, 0), LocalTime.of(6, 0), moscow))
    }

    @Test
    fun `cross-midnight 22-06 contains 23-30 same day`() {
        val now = moscowLocal("2026-05-26", "23:30:00")
        assertTrue(QuietHoursWindow.isWithinWindow(now, LocalTime.of(22, 0), LocalTime.of(6, 0), moscow))
    }

    @Test
    fun `cross-midnight 22-06 does not contain 12-00`() {
        val now = moscowLocal("2026-05-26", "12:00:00")
        assertFalse(QuietHoursWindow.isWithinWindow(now, LocalTime.of(22, 0), LocalTime.of(6, 0), moscow))
    }

    @Test
    fun `cross-midnight boundary - 06-00 is exclusive`() {
        val now = moscowLocal("2026-05-27", "06:00:00")
        assertFalse(QuietHoursWindow.isWithinWindow(now, LocalTime.of(22, 0), LocalTime.of(6, 0), moscow))
    }

    // ── Empty window (start == end) ──────────────────────────────────────

    @Test
    fun `empty window returns false`() {
        val now = moscowLocal("2026-05-26", "12:00:00")
        assertFalse(QuietHoursWindow.isWithinWindow(now, LocalTime.of(9, 0), LocalTime.of(9, 0), moscow))
    }

    // ── DST fall-back duplicated hour (America/New_York 2026-11-01) ──────
    //
    // On Sunday 2026-11-01, clocks fall back from 02:00 EDT to 01:00 EST.
    // Wall-clock 01:30 EXISTS TWICE: once as 01:30 EDT (UTC 05:30) and once
    // as 01:30 EST (UTC 06:30). Both must classify correctly against a
    // 23:00-02:00 quiet-hours window. Local time = 01:30 < 02:00 → inside.

    @Test
    fun `DST fall-back - first 01-30 EDT is inside 23-02 window`() {
        // 2026-11-01 01:30 EDT = UTC 05:30
        val firstOhOneThirty = Instant.parse("2026-11-01T05:30:00Z")
        assertTrue(
            QuietHoursWindow.isWithinWindow(
                firstOhOneThirty,
                LocalTime.of(23, 0),
                LocalTime.of(2, 0),
                newYork,
            ),
        )
    }

    @Test
    fun `DST fall-back - second 01-30 EST is also inside 23-02 window`() {
        // 2026-11-01 01:30 EST = UTC 06:30
        val secondOhOneThirty = Instant.parse("2026-11-01T06:30:00Z")
        assertTrue(
            QuietHoursWindow.isWithinWindow(
                secondOhOneThirty,
                LocalTime.of(23, 0),
                LocalTime.of(2, 0),
                newYork,
            ),
        )
    }

    @Test
    fun `DST fall-back - 03-30 EST is outside 23-02 window`() {
        // Past the duplicated-hour, local clock now at 03:30 EST.
        val laterMorning = Instant.parse("2026-11-01T08:30:00Z")
        assertFalse(
            QuietHoursWindow.isWithinWindow(
                laterMorning,
                LocalTime.of(23, 0),
                LocalTime.of(2, 0),
                newYork,
            ),
        )
    }

    // ── User-tz drift (UTC instant in different zones) ───────────────────

    @Test
    fun `same instant - inside Moscow window, outside New York window`() {
        // 2026-05-26 23:00:00 Moscow = 2026-05-26 20:00:00 UTC = 2026-05-26 16:00 New_York
        val now = moscowLocal("2026-05-26", "23:00:00")
        assertTrue(QuietHoursWindow.isWithinWindow(now, LocalTime.of(22, 0), LocalTime.of(6, 0), moscow))
        assertFalse(QuietHoursWindow.isWithinWindow(now, LocalTime.of(22, 0), LocalTime.of(6, 0), newYork))
    }
}
