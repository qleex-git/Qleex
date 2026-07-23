package com.qleex.bookings

import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.entity.MasterTimeBlock
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.*
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RescheduleSuggestionServiceTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var timeBlockRepository: MasterTimeBlockRepository

    @Mock private lateinit var recurringBreakExpander: com.qleex.masters.RecurringBreakExpander

    @Mock private lateinit var slotAvailabilityService: SlotAvailabilityService

    // Monday 2026-03-16T08:00:00Z
    private val fixedClock = Clock.fixed(Instant.parse("2026-03-16T08:00:00Z"), ZoneOffset.UTC)
    private val slotEngine = SlotEngine(fixedClock)
    private lateinit var service: RescheduleSuggestionService

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
    private val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testProfile(
        timezone: String = "UTC",
        bufferMinutes: Int = 0,
        minAdvanceMinutes: Int = 120,
        vacationStart: LocalDate? = null,
        vacationEnd: LocalDate? = null,
    ): MasterProfile {
        val p = MasterProfile(
            user = masterUser,
            displayName = "Test",
            city = "Moscow",
            timezone = timezone,
            bufferMinutes = bufferMinutes,
        )
        p.minAdvanceMinutes = minAdvanceMinutes
        p.vacationStart = vacationStart
        p.vacationEnd = vacationEnd
        setId(p, masterId)
        return p
    }

    private fun testMasterService(
        master: MasterProfile,
        durationMinutes: Int = 60,
    ): MasterService {
        val s = MasterService(master = master, name = "Test", priceKopecks = 200000, durationMinutes = durationMinutes)
        setId(s, serviceId)
        return s
    }

    private fun testBooking(
        master: MasterProfile,
        masterService: MasterService,
        startsAt: Instant,
        endsAt: Instant,
        status: BookingStatus = BookingStatus.CONFIRMED,
    ): Booking {
        val b = Booking(
            client = clientUser,
            master = master,
            service = masterService,
            startsAt = startsAt,
            endsAt = endsAt,
            status = status,
            servicePriceSnapshotKopecks = 200000,
            depositPercentSnapshot = 20,
        )
        setId(b, bookingId)
        return b
    }

    /** Create schedule for a specific day of week, 09:00-18:00 */
    private fun schedule(master: MasterProfile, dow: DayOfWeek): MasterSchedule {
        val s = MasterSchedule(
            master = master,
            dayOfWeek = dow,
            startTime = LocalTime.of(9, 0),
            endTime = LocalTime.of(18, 0),
        )
        setId(s, UUID.randomUUID())
        return s
    }

    private fun setupMocks(
        schedules: List<MasterSchedule> = emptyList(),
        bookings: List<Booking> = emptyList(),
        timeBlocks: List<MasterTimeBlock> = emptyList(),
    ) {
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(schedules)
        whenever(masterScheduleExceptionRepository.findAllByMasterIdAndExceptionDateBetween(eq(masterId), any(), any()))
            .thenReturn(emptyList())
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any()))
            .thenReturn(bookings)
        whenever(timeBlockRepository.findOverlappingRange(eq(masterId), any<Instant>(), any<Instant>()))
            .thenReturn(timeBlocks)
    }

    @BeforeEach
    fun setUp() {
        service = RescheduleSuggestionService(
            bookingRepository, masterScheduleRepository,
            masterScheduleExceptionRepository, timeBlockRepository,
            slotEngine, recurringBreakExpander, slotAvailabilityService, fixedClock,
        )
    }

    @Test
    fun `getSuggestions returns max five slots`() {
        // Clock: Monday 2026-03-16T08:00Z, minAdvance=120 → startDate = 2026-03-17 (Tue)
        val master = testProfile()
        val svc = testMasterService(master, durationMinutes = 60)

        // Schedule Tue-Fri (many slots available)
        val schedules = listOf(
            schedule(master, DayOfWeek.TUESDAY),
            schedule(master, DayOfWeek.WEDNESDAY),
            schedule(master, DayOfWeek.THURSDAY),
            schedule(master, DayOfWeek.FRIDAY),
        )
        setupMocks(schedules = schedules)

        // Booking on Tue 10:00-11:00 (existing booking we are rescheduling)
        val booking = testBooking(master, svc,
            startsAt = Instant.parse("2026-03-17T10:00:00Z"),
            endsAt = Instant.parse("2026-03-17T11:00:00Z"),
        )

        val result = service.getSuggestions(booking)

        assertEquals(5, result.size)
    }

    @Test
    fun `getSuggestions hides a scheduled day already at the daily cap (feature 13)`() {
        // Tuesday (the only scheduled day) already holds one booking. The rescheduled booking is on
        // Monday (unscheduled) so it only supplies master/service and never competes on Tuesday.
        val master = testProfile().apply { maxBookingsPerDay = 1 }
        val svc = testMasterService(master, durationMinutes = 60)
        setupMocks(
            schedules = listOf(schedule(master, DayOfWeek.TUESDAY)),
            bookings = listOf(
                testBooking(master, svc,
                    startsAt = Instant.parse("2026-03-17T10:00:00Z"),
                    endsAt = Instant.parse("2026-03-17T11:00:00Z")),
            ),
        )
        val rescheduled = testBooking(master, svc,
            startsAt = Instant.parse("2026-03-16T12:00:00Z"),
            endsAt = Instant.parse("2026-03-16T13:00:00Z"))

        assertTrue(service.getSuggestions(rescheduled).isEmpty()) // Tuesday at cap=1 → no suggestions

        master.maxBookingsPerDay = 2
        assertTrue(service.getSuggestions(rescheduled).isNotEmpty()) // cap=2 → Tuesday has room
    }

    @Test
    fun `getSuggestions excludes current booking slot`() {
        val master = testProfile()
        val svc = testMasterService(master, durationMinutes = 60)

        val schedules = listOf(schedule(master, DayOfWeek.TUESDAY))
        setupMocks(schedules = schedules)

        // Booking at Tue 09:00-10:00
        val booking = testBooking(master, svc,
            startsAt = Instant.parse("2026-03-17T09:00:00Z"),
            endsAt = Instant.parse("2026-03-17T10:00:00Z"),
        )

        val result = service.getSuggestions(booking)

        // The slot at 09:00 should be excluded
        assertFalse(result.any { it.startsAt == Instant.parse("2026-03-17T09:00:00Z") },
            "Current booking slot should be excluded from suggestions")
        assertTrue(result.isNotEmpty(), "Should still return other available slots")
    }

    @Test
    fun `getSuggestions respects time blocks`() {
        val master = testProfile()
        val svc = testMasterService(master, durationMinutes = 60)

        val schedules = listOf(schedule(master, DayOfWeek.TUESDAY))

        // Time block covers 09:00-12:00 on Tuesday
        val block = MasterTimeBlock(
            master = master,
            startsAt = Instant.parse("2026-03-17T09:00:00Z"),
            endsAt = Instant.parse("2026-03-17T12:00:00Z"),
            reason = "Personal",
        )
        setId(block, UUID.randomUUID())
        setupMocks(schedules = schedules, timeBlocks = listOf(block))

        val booking = testBooking(master, svc,
            startsAt = Instant.parse("2026-03-17T14:00:00Z"),
            endsAt = Instant.parse("2026-03-17T15:00:00Z"),
        )

        val result = service.getSuggestions(booking)

        // No slot should start before 12:00 on Tuesday
        for (slot in result) {
            if (slot.startsAt.atZone(ZoneOffset.UTC).toLocalDate() == LocalDate.of(2026, 3, 17)) {
                assertTrue(slot.startsAt >= Instant.parse("2026-03-17T12:00:00Z"),
                    "Slots should not overlap with time block, got ${slot.startsAt}")
            }
        }
    }

    @Test
    fun `getSuggestions empty when no schedule`() {
        val master = testProfile()
        val svc = testMasterService(master, durationMinutes = 60)
        setupMocks(schedules = emptyList())

        val booking = testBooking(master, svc,
            startsAt = Instant.parse("2026-03-17T10:00:00Z"),
            endsAt = Instant.parse("2026-03-17T11:00:00Z"),
        )

        val result = service.getSuggestions(booking)

        assertTrue(result.isEmpty(), "Should return empty list when master has no schedule")
    }

    @Test
    fun `getSuggestions returns slots in chronological order`() {
        val master = testProfile()
        val svc = testMasterService(master, durationMinutes = 60)

        val schedules = listOf(
            schedule(master, DayOfWeek.TUESDAY),
            schedule(master, DayOfWeek.WEDNESDAY),
        )
        setupMocks(schedules = schedules)

        val booking = testBooking(master, svc,
            startsAt = Instant.parse("2026-03-17T10:00:00Z"),
            endsAt = Instant.parse("2026-03-17T11:00:00Z"),
        )

        val result = service.getSuggestions(booking)

        assertTrue(result.size >= 2, "Should return at least 2 slots")
        for (i in 1 until result.size) {
            assertTrue(result[i].startsAt >= result[i - 1].startsAt,
                "Slots should be sorted chronologically: ${result[i - 1].startsAt} should be <= ${result[i].startsAt}")
        }
    }

    @Test
    fun `getSuggestions for a salon booking delegates to the salon-master path, not the owner's calendar`() {
        val master = testProfile()
        val svc = testMasterService(master, durationMinutes = 60)
        val booking = testBooking(master, svc,
            startsAt = Instant.parse("2026-03-18T10:00:00Z"),
            endsAt = Instant.parse("2026-03-18T11:00:00Z"),
        )
        // Mark it a salon booking — `booking.master` is the salon OWNER's profile; suggestions
        // must come from the assigned salon master, not that owner's calendar.
        booking.salonMaster = SalonMaster(salon = Salon(name = "S", owner = masterUser, city = "Moscow"), displayName = "S-Master")

        val expected = listOf(
            SlotDto(Instant.parse("2026-03-19T12:00:00Z"), Instant.parse("2026-03-19T13:00:00Z")),
        )
        whenever(slotAvailabilityService.getRescheduleSuggestionsForSalonMaster(booking, 5, 7)).thenReturn(expected)

        val result = service.getSuggestions(booking)

        assertEquals(expected, result)
        // The individual-master path must be entirely skipped for a salon booking.
        verify(masterScheduleRepository, never()).findAllByMasterId(any())
    }
}
