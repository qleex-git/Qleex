package com.qleex.masters

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterRecurringBreak
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterRecurringBreakRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

class RecurringBreakExpanderTest {

    private val repository = mock<MasterRecurringBreakRepository>()
    private val masterId = UUID.randomUUID()

    // 2026-01-05 is a Monday; 2026-01-12 the next Monday. UTC keeps the arithmetic obvious.
    private val zone = ZoneId.of("UTC")
    private val monday = LocalDate.of(2026, 1, 5)
    private fun atUtc(date: LocalDate, h: Int) = date.atTime(h, 0).atZone(zone).toInstant()

    // master is never dereferenced on the single-master path, so a bare mock suffices.
    private fun mondayLunch() = MasterRecurringBreak(
        master = mock<MasterProfile>(),
        dayOfWeek = DayOfWeek.MONDAY,
        startTime = LocalTime.of(12, 0),
        endTime = LocalTime.of(13, 0),
    )

    private fun expander(enabled: Boolean) =
        RecurringBreakExpander(repository, RecurringBreakProperties(enabled = enabled))

    @Test
    fun `flag off returns empty and never queries`() {
        val result = expander(enabled = false)
            .expandSlices(masterId, atUtc(monday, 0), atUtc(monday.plusDays(1), 0), "UTC")
        assertTrue(result.isEmpty())
        verify(repository, never()).findAllByMasterId(masterId)
    }

    @Test
    fun `expands a matching weekday into one slice`() {
        whenever(repository.findAllByMasterId(masterId)).thenReturn(listOf(mondayLunch()))
        val result = expander(enabled = true)
            .expandSlices(masterId, atUtc(monday, 0), atUtc(monday.plusDays(1), 0), "UTC")
        assertEquals(1, result.size)
        assertEquals(atUtc(monday, 12), result[0].startsAt)
        assertEquals(atUtc(monday, 13), result[0].endsAt)
    }

    @Test
    fun `non-matching weekday yields no slice`() {
        whenever(repository.findAllByMasterId(masterId)).thenReturn(listOf(mondayLunch()))
        val tuesday = monday.plusDays(1)
        val result = expander(enabled = true)
            .expandSlices(masterId, atUtc(tuesday, 0), atUtc(tuesday.plusDays(1), 0), "UTC")
        assertTrue(result.isEmpty())
    }

    @Test
    fun `expands every matching weekday across a multi-week range`() {
        whenever(repository.findAllByMasterId(masterId)).thenReturn(listOf(mondayLunch()))
        // 2026-01-05 .. 2026-01-12 covers two Mondays.
        val result = expander(enabled = true)
            .expandSlices(masterId, atUtc(monday, 0), atUtc(monday.plusDays(7), 13), "UTC")
        assertEquals(2, result.size)
    }

    @Test
    fun `empty when range is non-positive`() {
        whenever(repository.findAllByMasterId(masterId)).thenReturn(listOf(mondayLunch()))
        val t = atUtc(monday, 12)
        assertTrue(expander(enabled = true).expandSlices(masterId, t, t, "UTC").isEmpty())
    }
}
