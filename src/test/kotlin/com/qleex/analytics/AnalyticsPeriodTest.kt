package com.qleex.analytics

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate
import java.time.ZoneOffset

class AnalyticsPeriodTest {

    @Test
    fun `period creates half-open interval`() {
        val period = AnalyticsPeriod(
            from = LocalDate.of(2026, 3, 1),
            to = LocalDate.of(2026, 3, 7),
        )

        assertEquals(
            LocalDate.of(2026, 3, 1).atStartOfDay().toInstant(ZoneOffset.UTC),
            period.fromInstant,
        )
        assertEquals(
            LocalDate.of(2026, 3, 8).atStartOfDay().toInstant(ZoneOffset.UTC),
            period.toInstant,
        )
    }

    @Test
    fun `days is at least 1 for same-day period`() {
        val period = AnalyticsPeriod(
            from = LocalDate.of(2026, 3, 1),
            to = LocalDate.of(2026, 3, 1),
        )

        assertEquals(1, period.days)
    }

    @Test
    fun `comparison period has equal length`() {
        val period = AnalyticsPeriod(
            from = LocalDate.of(2026, 3, 8),
            to = LocalDate.of(2026, 3, 14),
        )

        // ChronoUnit.DAYS.between(2026-03-08, 2026-03-14) = 6, coerceAtLeast(1) = 6
        assertEquals(6, period.days)
        assertEquals(LocalDate.of(2026, 3, 2), period.comparisonFrom)
    }

    @Test
    fun `rejects invalid period where to is before from`() {
        assertThrows<IllegalArgumentException> {
            AnalyticsPeriod(
                from = LocalDate.of(2026, 3, 10),
                to = LocalDate.of(2026, 3, 1),
            )
        }
    }

    @Test
    fun `deltaPercent returns null for zero previous`() {
        assertNull(deltaPercent(10, 0))
    }

    @Test
    fun `deltaPercent calculates correctly`() {
        assertEquals(100.0, deltaPercent(20, 10))
        assertEquals(-50.0, deltaPercent(5, 10))
    }

    @Test
    fun `deltaAbsolute returns null for zero previous`() {
        assertNull(deltaAbsolute(5.0, 0.0))
    }

    @Test
    fun `deltaAbsolute calculates correctly`() {
        assertEquals(5.0, deltaAbsolute(15.0, 10.0))
    }
}
