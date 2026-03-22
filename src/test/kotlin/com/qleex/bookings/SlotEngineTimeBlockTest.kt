package com.qleex.bookings

import com.qleex.masters.TimeWindow
import com.qleex.masters.enums.DayOfWeek
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.*

class SlotEngineTimeBlockTest {

    private val fixedClock = Clock.fixed(Instant.parse("2026-03-16T06:00:00Z"), ZoneOffset.UTC)
    private val engine = SlotEngine(fixedClock)
    private val zone = ZoneId.of("UTC")

    private fun baseCtx(
        durationMinutes: Int = 60,
        timeBlocks: List<SlotEngine.TimeBlockSlice> = emptyList(),
        bookings: List<SlotEngine.BookingSlice> = emptyList(),
    ) = SlotEngine.SlotSearchContext(
        zone = zone,
        now = Instant.now(fixedClock),
        durationSeconds = durationMinutes * 60L,
        bufferSeconds = 0L,
        vacationStart = null,
        vacationEnd = null,
        schedulesByDow = mapOf(
            DayOfWeek.MONDAY to listOf(TimeWindow(LocalTime.of(9, 0), LocalTime.of(18, 0))),
        ),
        exceptionsByDate = emptyMap(),
        bookings = bookings,
        timeBlocks = timeBlocks,
    )

    // Monday = 2026-03-16

    @Test
    fun `slotsExcludeBlockedTime`() {
        val block = SlotEngine.TimeBlockSlice(
            startsAt = Instant.parse("2026-03-16T12:00:00Z"),
            endsAt = Instant.parse("2026-03-16T14:00:00Z"),
        )
        val ctx = baseCtx(durationMinutes = 60, timeBlocks = listOf(block))
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))

        // Slots overlapping 12:00-14:00 should be excluded
        val blocked = slots.filter { s ->
            s.startsAt < Instant.parse("2026-03-16T14:00:00Z") &&
                s.endsAt > Instant.parse("2026-03-16T12:00:00Z")
        }
        assertTrue(blocked.isEmpty(), "Slots during time block should be excluded")

        // Slot ending at 12:00 (11:00-12:00) should be present
        assertTrue(slots.any { it.startsAt == Instant.parse("2026-03-16T11:00:00Z") })
        // Slot starting at 14:00 (14:00-15:00) should be present
        assertTrue(slots.any { it.startsAt == Instant.parse("2026-03-16T14:00:00Z") })
    }

    @Test
    fun `timeBlockDoesNotApplyBufferLikeBookings`() {
        // Time block 12:00-13:00, NO buffer
        val block = SlotEngine.TimeBlockSlice(
            startsAt = Instant.parse("2026-03-16T12:00:00Z"),
            endsAt = Instant.parse("2026-03-16T13:00:00Z"),
        )
        val ctx = baseCtx(durationMinutes = 60, timeBlocks = listOf(block)).copy(bufferSeconds = 1800L)
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))

        // Slot at 13:00 should be available — block does NOT have buffer like bookings
        assertTrue(slots.any { it.startsAt == Instant.parse("2026-03-16T13:00:00Z") })
    }
}
