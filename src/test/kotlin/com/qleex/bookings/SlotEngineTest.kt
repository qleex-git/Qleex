package com.qleex.bookings

import com.qleex.bookings.enums.SlotType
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
        slotStepMinutes: Long = SlotEngine.DEFAULT_SLOT_STEP_MINUTES,
        slotType: SlotType = SlotType.FIXED,
        minLeadTimeMinutes: Long = SlotEngine.MIN_LEAD_TIME_MINUTES,
        timeBlocks: List<SlotEngine.TimeBlockSlice> = emptyList(),
        cyclicSchedule: SlotEngine.CyclicSchedule? = null,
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
        timeBlocks = timeBlocks,
        minLeadTimeMinutes = minLeadTimeMinutes,
        maxBookingsPerDay = maxBookingsPerDay,
        slotStepMinutes = slotStepMinutes,
        slotType = slotType,
        cyclicSchedule = cyclicSchedule,
    )

    // Monday = 2026-03-16

    // ── Feature 4: cyclic/shift schedule ─────────────────────────────────────
    // Every weekday open in the weekly grid, so any cyclic close/open below is
    // provably the ROTATION talking, not the weekly fallback.
    private val everyDayNineToSix = DayOfWeek.entries.associateWith {
        listOf(TimeWindow(LocalTime.of(9, 0), LocalTime.of(18, 0)))
    }

    private fun dayOffException(date: LocalDate) = MasterScheduleException(
        master = testMasterProfile(),
        exceptionDate = date,
        type = ScheduleExceptionType.DAY_OFF,
    )

    @Test
    fun `cyclic rotation opens its own window on a work day, replacing the weekly grid`() {
        // anchor = the test Monday → day 0 → a work day. Window 10:00-14:00 (not weekly 9-18).
        val ctx = baseCtx(
            durationMinutes = 60,
            schedulesByDow = everyDayNineToSix,
            cyclicSchedule = SlotEngine.CyclicSchedule(
                workDays = 2, offDays = 2,
                anchor = LocalDate.of(2026, 3, 16),
                start = LocalTime.of(10, 0), end = LocalTime.of(14, 0),
            ),
        )
        val slots = engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16))
        assertEquals(Instant.parse("2026-03-16T10:00:00Z"), slots.first().startsAt)
        assertEquals(Instant.parse("2026-03-16T13:00:00Z"), slots.last().startsAt) // 14:00 − 60min
    }

    @Test
    fun `cyclic rotation closes an off day even though the weekly grid would open it`() {
        // 2 work / 2 off from Mon 03-16 → Wed 03-18 is position 2 = off. Weekly grid IS open Wed.
        val ctx = baseCtx(
            schedulesByDow = everyDayNineToSix,
            cyclicSchedule = SlotEngine.CyclicSchedule(
                workDays = 2, offDays = 2,
                anchor = LocalDate.of(2026, 3, 16),
                start = LocalTime.of(10, 0), end = LocalTime.of(14, 0),
            ),
        )
        assertTrue(engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 18)).isEmpty())
    }

    @Test
    fun `cyclic rotation is closed outside its validity window`() {
        // A work day by phase, but the rotation only starts next week → closed today.
        val ctx = baseCtx(
            schedulesByDow = everyDayNineToSix,
            cyclicSchedule = SlotEngine.CyclicSchedule(
                workDays = 2, offDays = 2,
                anchor = LocalDate.of(2026, 3, 16),
                start = LocalTime.of(10, 0), end = LocalTime.of(14, 0),
                effectiveFrom = LocalDate.of(2026, 3, 23),
            ),
        )
        assertTrue(engine.findSlotsForDay(ctx, LocalDate.of(2026, 3, 16)).isEmpty())
    }

    @Test
    fun `a DAY_OFF exception overrides a cyclic work day`() {
        val date = LocalDate.of(2026, 3, 16)
        val ctx = baseCtx(
            schedulesByDow = everyDayNineToSix,
            exceptionsByDate = mapOf(date to dayOffException(date)),
            cyclicSchedule = SlotEngine.CyclicSchedule(
                workDays = 2, offDays = 2, anchor = date,
                start = LocalTime.of(10, 0), end = LocalTime.of(14, 0),
            ),
        )
        assertTrue(engine.findSlotsForDay(ctx, date).isEmpty())
    }

    @Test
    fun `vacation overrides a cyclic work day`() {
        val date = LocalDate.of(2026, 3, 16)
        val ctx = baseCtx(
            schedulesByDow = everyDayNineToSix,
            vacationStart = date, vacationEnd = date,
            cyclicSchedule = SlotEngine.CyclicSchedule(
                workDays = 2, offDays = 2, anchor = date,
                start = LocalTime.of(10, 0), end = LocalTime.of(14, 0),
            ),
        )
        assertTrue(engine.findSlotsForDay(ctx, date).isEmpty())
    }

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

    // ── Configurable slot step (Фаза 4, боль мастера №2) ──────────────────────

    @Test
    fun `findSlotsForDay steps the grid by the configured slotStepMinutes`() {
        val date = LocalDate.of(2026, 3, 16) // Monday, 9:00-18:00, 60-min service

        // step 15 (the default / today's behaviour): 9:00 … 17:00 inclusive → 33 candidates
        val step15 = engine.findSlotsForDay(baseCtx(durationMinutes = 60, slotStepMinutes = 15), date)
        assertEquals(33, step15.size)
        assertEquals(Instant.parse("2026-03-16T09:15:00Z"), step15[1].startsAt)

        // step 30: 9:00, 9:30 … 17:00 → 17 candidates
        val step30 = engine.findSlotsForDay(baseCtx(durationMinutes = 60, slotStepMinutes = 30), date)
        assertEquals(17, step30.size)
        assertEquals(Instant.parse("2026-03-16T09:30:00Z"), step30[1].startsAt)
        assertTrue(
            step30.all { it.startsAt.atZone(zone).minute % 30 == 0 },
            "every start must sit on the 30-minute grid",
        )

        // step 60: 9:00, 10:00 … 17:00 → 9 candidates
        val step60 = engine.findSlotsForDay(baseCtx(durationMinutes = 60, slotStepMinutes = 60), date)
        assertEquals(9, step60.size)
        assertEquals(Instant.parse("2026-03-16T10:00:00Z"), step60[1].startsAt)
        assertEquals(Instant.parse("2026-03-16T17:00:00Z"), step60.last().startsAt)
    }

    @Test
    fun `findSlotsForDay keeps the grid on the step when the service duration is not a multiple of it`() {
        // 45-min service on a 30-min grid: starts stay on :00/:30, ends do NOT.
        val date = LocalDate.of(2026, 3, 16)
        val slots = engine.findSlotsForDay(baseCtx(durationMinutes = 45, slotStepMinutes = 30), date)

        assertEquals(17, slots.size) // 9:00 … 17:00 by 30 min
        assertEquals(Instant.parse("2026-03-16T09:00:00Z"), slots.first().startsAt)
        assertEquals(Instant.parse("2026-03-16T09:45:00Z"), slots.first().endsAt)
        assertEquals(Instant.parse("2026-03-16T17:00:00Z"), slots.last().startsAt)
        assertEquals(Instant.parse("2026-03-16T17:45:00Z"), slots.last().endsAt)
        assertTrue(
            slots.all { it.endsAt <= Instant.parse("2026-03-16T18:00:00Z") },
            "no slot may spill past the end of the working window",
        )
        assertTrue(slots.all { it.startsAt.atZone(zone).minute % 30 == 0 })
    }

    @Test
    fun `slotStepMinutes also drives split-day windows and CUSTOM_HOURS exceptions`() {
        val date = LocalDate.of(2026, 3, 16)

        // Split day: each window is stepped independently, both anchored at their own start.
        val twoWindows = mapOf(
            DayOfWeek.MONDAY to listOf(
                TimeWindow(LocalTime.of(9, 0), LocalTime.of(11, 0)),
                TimeWindow(LocalTime.of(15, 30), LocalTime.of(17, 30)),
            ),
        )
        val split = engine.findSlotsForDay(
            baseCtx(durationMinutes = 60, schedulesByDow = twoWindows, slotStepMinutes = 60),
            date,
        )
        assertEquals(
            listOf(
                Instant.parse("2026-03-16T09:00:00Z"),
                Instant.parse("2026-03-16T10:00:00Z"),
                Instant.parse("2026-03-16T15:30:00Z"),
                Instant.parse("2026-03-16T16:30:00Z"),
            ),
            split.map { it.startsAt },
        )

        // CUSTOM_HOURS 14:00-16:00 with a 60-min step → 14:00 and 15:00 only.
        val exception = MasterScheduleException(
            master = testMasterProfile(),
            exceptionDate = date,
            type = ScheduleExceptionType.CUSTOM_HOURS,
            startTime = LocalTime.of(14, 0),
            endTime = LocalTime.of(16, 0),
        )
        val custom = engine.findSlotsForDay(
            baseCtx(
                durationMinutes = 60,
                exceptionsByDate = mapOf(date to exception),
                slotStepMinutes = 60,
            ),
            date,
        )
        assertEquals(
            listOf(Instant.parse("2026-03-16T14:00:00Z"), Instant.parse("2026-03-16T15:00:00Z")),
            custom.map { it.startsAt },
        )
    }

    @Test
    fun `a finer step is not merely more generous — it invents starts the coarse grid never offers`() {
        // The catalog-probe false-positive guard. 09:00-10:00 window, 30-min service,
        // one booking 09:00-09:30.
        val schedule = mapOf(
            DayOfWeek.MONDAY to listOf(TimeWindow(LocalTime.of(9, 0), LocalTime.of(10, 0))),
        )
        val booked = listOf(
            SlotEngine.BookingSlice(
                Instant.parse("2026-03-16T09:00:00Z"),
                Instant.parse("2026-03-16T09:30:00Z"),
            ),
        )
        val date = LocalDate.of(2026, 3, 16)

        // Real grid (step 60, anchored on the window start): the only candidate is 09:00,
        // which the booking blocks → the day is genuinely full.
        assertTrue(
            engine.findSlotsForDay(
                baseCtx(durationMinutes = 30, schedulesByDow = schedule, bookings = booked, slotStepMinutes = 60),
                date,
            ).isEmpty(),
        )

        // A 15-min probe grid would report 09:30 as free — a start that does not exist on
        // the master's grid. This is why every availability surface must pass the real step.
        assertEquals(
            listOf(Instant.parse("2026-03-16T09:30:00Z")),
            engine.findSlotsForDay(
                baseCtx(durationMinutes = 30, schedulesByDow = schedule, bookings = booked, slotStepMinutes = 15),
                date,
            ).map { it.startsAt },
        )
    }

    @Test
    fun `default slotStepMinutes preserves today's 15-minute grid exactly`() {
        val date = LocalDate.of(2026, 3, 16)
        val explicit15 = engine.findSlotsForDay(baseCtx(durationMinutes = 60, slotStepMinutes = 15), date)
        val defaulted = engine.findSlotsForDay(baseCtx(durationMinutes = 60), date)
        assertEquals(explicit15.map { it.startsAt }, defaulted.map { it.startsAt })
        assertEquals(15L, SlotEngine.DEFAULT_SLOT_STEP_MINUTES)
    }

    // ── «Тип слотов» (Фаза 4, паритет с YCLIENTS) ─────────────────────────────

    private val monday = LocalDate.of(2026, 3, 16)

    private fun bookingSlice(from: String, to: String) =
        SlotEngine.BookingSlice(Instant.parse("2026-03-16T$from:00Z"), Instant.parse("2026-03-16T$to:00Z"))

    private fun at(hhmm: String) = Instant.parse("2026-03-16T$hhmm:00Z")

    @Test
    fun `FIXED is the default and is byte-identical to the pre-type grid`() {
        // The counterpart of the slot-step invariance test above: switching the engine to a
        // mode-dispatched candidate list must not move a single existing start, end or gap
        // score. Exercised across steps, service durations, buffers and a booked day.
        for (step in listOf(5L, 10L, 15L, 20L, 30L, 60L)) {
            for (duration in listOf(30, 45, 60, 90)) {
                for (buffer in listOf(0, 15)) {
                    val bookings = listOf(bookingSlice("11:00", "12:00"), bookingSlice("15:30", "16:15"))
                    val explicit = engine.findSlotsForDay(
                        baseCtx(
                            durationMinutes = duration,
                            bufferMinutes = buffer,
                            bookings = bookings,
                            slotStepMinutes = step,
                            slotType = SlotType.FIXED,
                        ),
                        monday,
                    )
                    val defaulted = engine.findSlotsForDay(
                        baseCtx(
                            durationMinutes = duration,
                            bufferMinutes = buffer,
                            bookings = bookings,
                            slotStepMinutes = step,
                        ),
                        monday,
                    )
                    assertEquals(
                        defaulted.map { Triple(it.startsAt, it.endsAt, it.gapScore) },
                        explicit.map { Triple(it.startsAt, it.endsAt, it.gapScore) },
                        "FIXED must equal the default for step=$step duration=$duration buffer=$buffer",
                    )
                    // …and the default must still be the even grid anchored on the window start.
                    if (defaulted.isNotEmpty()) {
                        assertEquals(at("09:00"), defaulted.first().startsAt)
                        assertTrue(
                            defaulted.all {
                                Duration.between(at("09:00"), it.startsAt).toMinutes() % step == 0L
                            },
                            "every FIXED start must sit on the step-$step grid",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `PACKED anchors candidates on the ends of the bookings already in the window`() {
        // 09:00-18:00, 60-min service, one 45-minute booking at 09:00. On the 60-minute
        // FIXED grid the master would offer 10:00 onwards and the 09:45-10:00 quarter hour
        // is dead. PACKED offers 09:45 — flush against the neighbour.
        val bookings = listOf(bookingSlice("09:00", "09:45"))

        assertEquals(
            listOf(at("09:45")),
            engine.findSlotsForDay(
                baseCtx(durationMinutes = 60, bookings = bookings, slotType = SlotType.PACKED),
                monday,
            ).map { it.startsAt },
        )

        // Two bookings → two anchors, plus the window start when it is still free.
        val two = listOf(bookingSlice("10:00", "10:30"), bookingSlice("13:00", "14:20"))
        assertEquals(
            listOf(at("09:00"), at("10:30"), at("14:20")),
            engine.findSlotsForDay(
                baseCtx(durationMinutes = 30, bookings = two, slotType = SlotType.PACKED),
                monday,
            ).map { it.startsAt },
        )
    }

    @Test
    fun `PACKED offsets each anchor by the buffer, and drops anchors the buffer makes unusable`() {
        // Buffer 20 min: the anchor after a 09:00-09:45 booking is 10:05, not 09:45.
        assertEquals(
            listOf(at("10:05")),
            engine.findSlotsForDay(
                baseCtx(
                    durationMinutes = 60,
                    bufferMinutes = 20,
                    bookings = listOf(bookingSlice("09:00", "09:45")),
                    slotType = SlotType.PACKED,
                ),
                monday,
            ).map { it.startsAt },
        )

        // An anchor whose service would spill past the end of the window is not offered.
        assertTrue(
            engine.findSlotsForDay(
                baseCtx(
                    durationMinutes = 60,
                    bookings = listOf(bookingSlice("09:00", "17:30")),
                    slotType = SlotType.PACKED,
                ),
                monday,
            ).isEmpty(),
            "17:30 + 60 min runs past the 18:00 window end → no candidate",
        )
    }

    @Test
    fun `PACKED on a window with no bookings yet offers exactly the window start`() {
        // Documented product decision: PACKED does NOT fall back to the FIXED grid when the
        // window is still empty. A fallback would make the day collapse from 33 offers to 1
        // the instant the first booking lands; growing one anchor per booking from the top
        // of the window is continuous and is what "pack the day" means.
        val slots = engine.findSlotsForDay(
            baseCtx(durationMinutes = 60, slotType = SlotType.PACKED),
            monday,
        )
        assertEquals(listOf(at("09:00")), slots.map { it.startsAt })

        // Split day → one anchor per window, each at its own start.
        val twoWindows = mapOf(
            DayOfWeek.MONDAY to listOf(
                TimeWindow(LocalTime.of(9, 0), LocalTime.of(11, 0)),
                TimeWindow(LocalTime.of(15, 30), LocalTime.of(17, 30)),
            ),
        )
        assertEquals(
            listOf(at("09:00"), at("15:30")),
            engine.findSlotsForDay(
                baseCtx(durationMinutes = 60, schedulesByDow = twoWindows, slotType = SlotType.PACKED),
                monday,
            ).map { it.startsAt },
        )
    }

    @Test
    fun `PACKED does not widen what is bookable — every other rule still applies`() {
        val bookings = listOf(bookingSlice("09:00", "09:45"))

        // 1. Lead time. "now" is 06:00; a 300-minute min-advance pushes the cutoff to 11:00,
        //    so the 09:45 anchor is suppressed exactly as a FIXED candidate would be.
        assertTrue(
            engine.findSlotsForDay(
                baseCtx(
                    durationMinutes = 60,
                    bookings = bookings,
                    slotType = SlotType.PACKED,
                    minLeadTimeMinutes = 300,
                ),
                monday,
            ).isEmpty(),
        )

        // 2. Time blocks. A block covering the anchor removes it.
        assertTrue(
            engine.findSlotsForDay(
                baseCtx(
                    durationMinutes = 60,
                    bookings = bookings,
                    slotType = SlotType.PACKED,
                    timeBlocks = listOf(
                        SlotEngine.TimeBlockSlice(at("09:30"), at("11:00")),
                    ),
                ),
                monday,
            ).isEmpty(),
        )

        // 3. Daily cap. The day is already at the cap → no slots, whatever the type.
        assertTrue(
            engine.findSlotsForDay(
                baseCtx(
                    durationMinutes = 60,
                    bookings = bookings,
                    slotType = SlotType.PACKED,
                    maxBookingsPerDay = 1,
                ),
                monday,
            ).isEmpty(),
        )

        // 4. Vacation / day-off resolution is upstream of candidate generation.
        assertTrue(
            engine.findSlotsForDay(
                baseCtx(
                    durationMinutes = 60,
                    bookings = bookings,
                    slotType = SlotType.PACKED,
                    vacationStart = monday,
                    vacationEnd = monday,
                ),
                monday,
            ).isEmpty(),
        )

        // 5. PACKED is a SUBSET of what a 1-minute FIXED grid would enumerate — it can never
        //    invent a start that overlaps a booking, so it cannot weaken the overlap guard.
        val fineGrid = engine.findSlotsForDay(
            baseCtx(durationMinutes = 60, bookings = bookings, slotStepMinutes = 1),
            monday,
        ).map { it.startsAt }.toSet()
        val packed = engine.findSlotsForDay(
            baseCtx(durationMinutes = 60, bookings = bookings, slotType = SlotType.PACKED),
            monday,
        ).map { it.startsAt }
        assertTrue(packed.isNotEmpty() && fineGrid.containsAll(packed))
    }

    @Test
    fun `a probe on the wrong TYPE invents starts the master's real grid never offers`() {
        // The catalog-probe guard, restated for the type. Same window, same bookings —
        // only the type differs, and the two candidate sets are disjoint apart from
        // what the booking blocks. This is why slotType has to travel with slotStepMinutes
        // down every availability surface (catalog probe, findNextSlotBatch, waitlist,
        // reschedule suggestions), not just /slots.
        val schedule = mapOf(
            DayOfWeek.MONDAY to listOf(TimeWindow(LocalTime.of(9, 0), LocalTime.of(11, 0))),
        )
        val bookings = listOf(bookingSlice("09:00", "09:20"))

        val realGrid = engine.findSlotsForDay(
            baseCtx(
                durationMinutes = 60,
                schedulesByDow = schedule,
                bookings = bookings,
                slotType = SlotType.PACKED,
            ),
            monday,
        ).map { it.startsAt }
        assertEquals(listOf(at("09:20")), realGrid)

        val fixedProbe = engine.findSlotsForDay(
            baseCtx(
                durationMinutes = 60,
                schedulesByDow = schedule,
                bookings = bookings,
                slotStepMinutes = 30,
                slotType = SlotType.FIXED,
            ),
            monday,
        ).map { it.startsAt }
        assertEquals(listOf(at("09:30"), at("10:00")), fixedProbe)
        assertTrue(
            fixedProbe.none { it in realGrid },
            "a FIXED probe reports starts a PACKED master cannot actually offer",
        )
    }
}
