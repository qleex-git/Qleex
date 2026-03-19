package com.qleex.bookings.recurring

import com.qleex.masters.enums.DayOfWeek
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

class RecurrencePolicyTest {

    @Test
    fun `advanceDate adds weeks correctly`() {
        val date = LocalDate.of(2026, 3, 2) // Monday
        assertEquals(LocalDate.of(2026, 3, 9), RecurrencePolicy.advanceDate(date, 1))
        assertEquals(LocalDate.of(2026, 3, 16), RecurrencePolicy.advanceDate(date, 2))
        assertEquals(LocalDate.of(2026, 3, 30), RecurrencePolicy.advanceDate(date, 4))
    }

    @Test
    fun `toInstant converts local date-time to instant in timezone`() {
        val date = LocalDate.of(2026, 3, 15)
        val time = LocalTime.of(10, 0)
        val instant = RecurrencePolicy.toInstant(date, time, "Europe/Moscow")
        // Moscow is UTC+3
        assertEquals(Instant.parse("2026-03-15T07:00:00Z"), instant)
    }

    @Test
    fun `toInstant handles DST spring-forward`() {
        // CET (Europe/Berlin): clocks spring forward at 2:00 → 3:00 on last Sunday of March
        // 2026-03-29 is last Sunday of March
        val date = LocalDate.of(2026, 3, 29)
        val time = LocalTime.of(2, 30) // nonexistent time
        val instant = RecurrencePolicy.toInstant(date, time, "Europe/Berlin")
        // Spring forward: 2:30 becomes 3:30 CET = 1:30 UTC
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"), instant)
    }

    @Test
    fun `extractLocalParts extracts day and time from instant`() {
        val instant = Instant.parse("2026-03-15T07:00:00Z") // 10:00 in Moscow
        val (dow, time) = RecurrencePolicy.extractLocalParts(instant, "Europe/Moscow")
        assertEquals(DayOfWeek.SUNDAY, dow)
        assertEquals(LocalTime.of(10, 0), time)
    }

    @Test
    fun `isExpired returns true when nextDate is after endsOn`() {
        assertTrue(RecurrencePolicy.isExpired(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 3, 31)))
        assertFalse(RecurrencePolicy.isExpired(LocalDate.of(2026, 3, 31), LocalDate.of(2026, 3, 31)))
        assertFalse(RecurrencePolicy.isExpired(LocalDate.of(2026, 3, 31), null))
    }

    @Test
    fun `isUngeneratable at threshold`() {
        assertFalse(RecurrencePolicy.isUngeneratable(3))
        assertTrue(RecurrencePolicy.isUngeneratable(4))
        assertTrue(RecurrencePolicy.isUngeneratable(5))
    }
}
