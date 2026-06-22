package com.qleex.bookings

import com.qleex.masters.TimeWindow
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.*
import java.util.UUID

class SlotEngineTest {

    private val fixedClock = Clock.fixed(Instant.parse("2026-03-16T06:00:00Z"), ZoneOffset.UTC)
    private val engine = SlotEngine(fixedClock)
    private val zone = ZoneId.of("UTC")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val p = MasterProfile(user = masterUser, displayName = "Test", city = "Moscow", timezone = "UTC")
        setId(p, masterId)
        return p
    }

    private fun baseCtx(
        durationMinutes: Int = 60,
        bufferMinutes: Int = 0,
        schedulesByDow: Map<DayOfWeek, List<TimeWindow>> = mapOf(
            DayOfWeek.MONDAY to listOf(TimeWindow(LocalTime.of(9, 0), LocalTime.of(18, 0))),
        ),
        exceptionsByDate: Map<LocalDate, MasterScheduleException> = emptyMap(),
        bookings: List<SlotEngine.BookingSlice> = emptyList(),
        vacationStart: LocalDate? = null,
        vacationEnd: LocalDate? = null,
        maxBookingsPerDay: Int? = null,
    ) = SlotEngine.SlotSearchContext(
        zone = zone,
        now = Instant.now(fixedClock),
        durationSeconds = durationMinutes * 60L,
        bufferSeconds = bufferMinutes * 60L,
        vacationStart = vacationStart,
        vacationEnd = vacationEnd,
        schedulesByDow = schedulesByDow,
        exceptionsByDate = exceptionsByDate,
        bookings = bookings,
        maxBookingsPerDay = maxBookingsPerDay,
    )

    // Monday = 2026-03-16

    @Test
    fun `findSlotsForDay generates slots with 15min stepping`() {
        val ctx = baseCtx(durationMinutes = 60)
        val date = LocalDate.of(2026, 3, 16) // Monday
        val slots = engine.findSlotsForDay(ctx, date)

        // 9:00-18:00, 60min duration, 15min step → 9h window
        // candidates: 9:00, 9:15, 9:30, ..., 17:00 → 33 candidates
        assertTrue(slots.isNotEmpty())
        assertEquals(
            Instant.parse("2026-03-16T09:00:00Z"),
            slots.first().startsAt,
        )
        assertEquals(
            Instant.parse("2026-03-16T17:00:00Z"),
            slots.last().startsAt,
        )
        // All slots should be 60 min
        slots.forEach { s ->
            assertEquals(3600, Duration.between(s.startsAt, s.endsAt).seconds)
        }
    }

    @Test
    fun `findSlotsForDay excludes overlapping bookings`() {
        val booking = SlotEngine.BookingSlice(
            startsAt = Instant.parse("2026-03-16T10:00:00Z"),
            endsAt = Instant.parse("2026-03-16T11:00:00Z"),
        )
        val ctx = baseCtx(durationMinutes = 60, bookings = listOf(booking))
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))

        // Slots overlapping 10:00-11:00 should be excluded
        val blocked = slots.filter { s ->
            s.startsAt < Instant.parse("2026-03-16T11:00:00Z") &&
                s.endsAt > Instant.parse("2026-03-16T10:00:00Z")
        }
        assertTrue(blocked.isEmpty())
        // 9:00 slot (9:00-10:00) should be present
        assertTrue(slots.any { it.startsAt == Instant.parse("2026-03-16T09:00:00Z") })
    }

    @Test
    fun `findSlotsForDay returns no slots when the day is at the anti-burnout cap (feature 13)`() {
        val b1 = SlotEngine.BookingSlice(Instant.parse("2026-03-16T10:00:00Z"), Instant.parse("2026-03-16T11:00:00Z"))
        val b2 = SlotEngine.BookingSlice(Instant.parse("2026-03-16T12:00:00Z"), Instant.parse("2026-03-16T13:00:00Z"))
        val date = LocalDate.of(2026, 3, 16)

        // 2 bookings, cap = 2 → day full → no slots (even though 14:00-18:00 is physically free).
        assertTrue(engine.findSlotsForDay(baseCtx(bookings = listOf(b1, b2), maxBookingsPerDay = 2), date).isEmpty())
        // cap = 3 → still room → slots offered.
        assertTrue(engine.findSlotsForDay(baseCtx(bookings = listOf(b1, b2), maxBookingsPerDay = 3), date).isNotEmpty())
        // null cap → only the two bookings block their own slots, the rest of the day stays open.
        assertTrue(engine.findSlotsForDay(baseCtx(bookings = listOf(b1, b2), maxBookingsPerDay = null), date).isNotEmpty())
    }

    @Test
    fun `findSlotsForDay respects buffer after booking`() {
        val booking = SlotEngine.BookingSlice(
            startsAt = Instant.parse("2026-03-16T10:00:00Z"),
            endsAt = Instant.parse("2026-03-16T11:00:00Z"),
        )
        val ctx = baseCtx(durationMinutes = 60, bufferMinutes = 30, bookings = listOf(booking))
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))

        // Buffer extends booking block to 11:30. Slots starting before 11:30 and ending after 10:00 are blocked.
        // 10:30 start → 10:30 < 11:30 (booking.endsAt+buffer) → blocked
        assertFalse(slots.any { it.startsAt == Instant.parse("2026-03-16T10:30:00Z") })
        // 11:30 start → 11:30 >= 11:30 → free
        assertTrue(slots.any { it.startsAt == Instant.parse("2026-03-16T11:30:00Z") })
    }

    @Test
    fun `findSlotsForDay skips past slots`() {
        // Clock is at 2026-03-16T06:00:00Z, MIN_LEAD_TIME = 30 min → cutoff at 06:30
        // Schedule 05:00-18:00
        val ctx = baseCtx(
            durationMinutes = 60,
            schedulesByDow = mapOf(
                DayOfWeek.MONDAY to listOf(TimeWindow(LocalTime.of(5, 0), LocalTime.of(18, 0))),
            ),
        )
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))
        // All slots should start at or after 06:30
        assertTrue(slots.all { it.startsAt >= Instant.parse("2026-03-16T06:30:00Z") })
    }

    @Test
    fun `findSlotsForDay returns empty for vacation day`() {
        val ctx = baseCtx(
            vacationStart = LocalDate.of(2026, 3, 15),
            vacationEnd = LocalDate.of(2026, 3, 20),
        )
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))
        assertTrue(slots.isEmpty())
    }

    @Test
    fun `findSlotsForDay returns empty for DAY_OFF exception`() {
        val profile = testMasterProfile()
        val exception = MasterScheduleException(
            master = profile,
            exceptionDate = LocalDate.of(2026, 3, 16),
            type = ScheduleExceptionType.DAY_OFF,
        )
        val ctx = baseCtx(exceptionsByDate = mapOf(LocalDate.of(2026, 3, 16) to exception))
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))
        assertTrue(slots.isEmpty())
    }

    @Test
    fun `findSlotsForDay uses CUSTOM_HOURS exception`() {
        val profile = testMasterProfile()
        val exception = MasterScheduleException(
            master = profile,
            exceptionDate = LocalDate.of(2026, 3, 16),
            type = ScheduleExceptionType.CUSTOM_HOURS,
            startTime = LocalTime.of(14, 0),
            endTime = LocalTime.of(16, 0),
        )
        val ctx = baseCtx(
            durationMinutes = 60,
            exceptionsByDate = mapOf(LocalDate.of(2026, 3, 16) to exception),
        )
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))
        // Custom hours 14:00-16:00, 60 min slots, 15 min step
        // Candidates: 14:00, 14:15, 14:30, 14:45, 15:00
        assertTrue(slots.isNotEmpty())
        assertTrue(slots.all { it.startsAt >= Instant.parse("2026-03-16T14:00:00Z") })
        assertTrue(slots.all { it.endsAt <= Instant.parse("2026-03-16T16:00:00Z") })
    }

    @Test
    fun `findFirstSlot short-circuits on first available day`() {
        // No schedule on Monday, schedule on Tuesday
        val ctx = baseCtx(
            durationMinutes = 60,
            schedulesByDow = mapOf(
                DayOfWeek.TUESDAY to listOf(TimeWindow(LocalTime.of(9, 0), LocalTime.of(18, 0))),
            ),
        )
        val slot = engine.findFirstSlot(ctx, LocalDate.of(2026, 3, 16), 14) // Monday
        assertNotNull(slot)
        // Should be Tuesday 2026-03-17
        assertEquals(
            Instant.parse("2026-03-17T09:00:00Z"),
            slot!!.startsAt,
        )
    }

    @Test
    fun `findSlotsForDay populates a gapScore on every slot (A4)`() {
        val ctx = baseCtx(durationMinutes = 60)
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))
        assertTrue(slots.isNotEmpty())
        assertTrue(slots.all { it.gapScore != null }, "every returned slot carries a gapScore")
    }

    @Test
    fun `gapScore for a first-window slot is not inflated by a booking in a later window (A4 split-day)`() {
        val twoWindows = mapOf(
            DayOfWeek.MONDAY to listOf(
                TimeWindow(LocalTime.of(9, 0), LocalTime.of(11, 0)),
                TimeWindow(LocalTime.of(15, 0), LocalTime.of(18, 0)),
            ),
        )
        // Booking lives entirely in the SECOND window.
        val laterBooking = SlotEngine.BookingSlice(
            Instant.parse("2026-03-16T16:00:00Z"),
            Instant.parse("2026-03-16T17:00:00Z"),
        )
        val ctx = baseCtx(durationMinutes = 60, schedulesByDow = twoWindows, bookings = listOf(laterBooking))
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))

        val nineAm = slots.first { it.startsAt == Instant.parse("2026-03-16T09:00:00Z") }
        // The first window has no in-window bookings → neutral 100, NOT a score
        // inflated (~360) by treating the 16:00 booking as the next neighbour.
        assertEquals(100, nineAm.gapScore)
    }
}
