package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.SlotType
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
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
class NextSlotServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var timeBlockRepository: com.qleex.masters.repository.MasterTimeBlockRepository

    @Mock private lateinit var recurringBreakExpander: com.qleex.masters.RecurringBreakExpander

    // Monday 2026-03-16T08:00:00Z
    private val fixedClock = Clock.fixed(Instant.parse("2026-03-16T08:00:00Z"), ZoneOffset.UTC)
    private val slotEngine = SlotEngine(fixedClock)
    private lateinit var nextSlotService: NextSlotService

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val serviceId2 = UUID.fromString("00000000-0000-0000-0000-000000000021")
    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testProfile(
        timezone: String = "UTC",
        bufferMinutes: Int = 0,
        vacationStart: LocalDate? = null,
        vacationEnd: LocalDate? = null,
        minAdvanceMinutes: Int = 30, // engine floor; these tests assert next-slot logic, not lead-time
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

    private fun testService(
        id: UUID = serviceId,
        durationMinutes: Int = 60,
        priceKopecks: Long = 200000L,
        master: MasterProfile? = null,
    ): MasterService {
        val m = master ?: testProfile()
        val s = MasterService(master = m, name = "Test", priceKopecks = priceKopecks, durationMinutes = durationMinutes)
        setId(s, id)
        return s
    }

    private fun mondaySchedule(master: MasterProfile): MasterSchedule {
        val s = MasterSchedule(
            master = master,
            dayOfWeek = DayOfWeek.MONDAY,
            startTime = LocalTime.of(9, 0),
            endTime = LocalTime.of(18, 0),
        )
        setId(s, UUID.randomUUID())
        return s
    }

    @BeforeEach
    fun setUp() {
        nextSlotService = NextSlotService(
            slotEngine, masterProfileRepository, masterServiceRepository,
            masterScheduleRepository, masterScheduleExceptionRepository,
            bookingRepository, timeBlockRepository, recurringBreakExpander, fixedClock,
        )
    }

    private fun setupStandalone(
        profile: MasterProfile = testProfile(),
        services: List<MasterService> = listOf(testService(master = profile)),
        schedules: List<MasterSchedule> = listOf(mondaySchedule(profile)),
        exceptions: List<MasterScheduleException> = emptyList(),
        bookings: List<Booking> = emptyList(),
    ) {
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(services)
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(schedules)
        whenever(masterScheduleExceptionRepository.findAllByMasterIdAndExceptionDateBetween(eq(masterId), any(), any()))
            .thenReturn(exceptions)
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any()))
            .thenReturn(bookings)
    }

    @Test
    fun `findNextSlot returns first available slot`() {
        val profile = testProfile()
        setupStandalone(profile = profile)
        val result = nextSlotService.findNextSlot(masterId, null)
        assertNotNull(result)
        assertEquals(Instant.parse("2026-03-16T09:00:00Z"), result!!.startsAt)
    }

    @Test
    fun `findNextSlot honours master minAdvanceMinutes (no slot inside the lead window)`() {
        // Clock is Mon 08:00; with min-advance 120 the 09:00 slot (60 min out) is
        // not bookable — the first offered slot must be >= 10:00. Guards the
        // invariant that a listed slot is accepted by createBooking.
        val profile = testProfile(minAdvanceMinutes = 120)
        setupStandalone(profile = profile)
        val result = nextSlotService.findNextSlot(masterId, null)
        assertNotNull(result)
        assertEquals(Instant.parse("2026-03-16T10:00:00Z"), result!!.startsAt)
    }

    @Test
    fun `findNextSlot vacation master returns null`() {
        val profile = testProfile(vacationStart = LocalDate.of(2026, 3, 15), vacationEnd = LocalDate.of(2026, 3, 30))
        setupStandalone(profile = profile)
        val result = nextSlotService.findNextSlot(masterId, null)
        assertNull(result)
    }

    @Test
    fun `findNextSlot no active services returns null`() {
        val profile = testProfile()
        setupStandalone(profile = profile, services = emptyList())
        val result = nextSlotService.findNextSlot(masterId, null)
        assertNull(result)
    }

    @Test
    fun `findNextSlot no schedule returns null`() {
        val profile = testProfile()
        setupStandalone(profile = profile, schedules = emptyList())
        val result = nextSlotService.findNextSlot(masterId, null)
        assertNull(result)
    }

    @Test
    fun `findNextSlot uses min duration service not min price`() {
        val profile = testProfile()
        val shortService = testService(id = serviceId, durationMinutes = 30, priceKopecks = 500000, master = profile) // expensive, short
        val longService = testService(id = serviceId2, durationMinutes = 120, priceKopecks = 100000, master = profile) // cheap, long
        setupStandalone(profile = profile, services = listOf(longService, shortService))

        val result = nextSlotService.findNextSlot(masterId, null)
        assertNotNull(result)
        // Should use 30-min service → slot ends at 09:30
        assertEquals(Instant.parse("2026-03-16T09:30:00Z"), result!!.endsAt)
    }

    @Test
    fun `findNextSlot with specific serviceId uses that duration`() {
        val profile = testProfile()
        val svc = testService(id = serviceId, durationMinutes = 120, master = profile)
        setupStandalone(profile = profile, services = listOf(svc))

        val result = nextSlotService.findNextSlot(masterId, serviceId)
        assertNotNull(result)
        assertEquals(Instant.parse("2026-03-16T11:00:00Z"), result!!.endsAt) // 9:00 + 120 min
    }

    @Test
    fun `findNextSlot invalid serviceId throws`() {
        val profile = testProfile()
        val svc = testService(id = serviceId, master = profile)
        setupStandalone(profile = profile, services = listOf(svc))

        val bogusId = UUID.randomUUID()
        assertThrows(BusinessRuleException::class.java) {
            nextSlotService.findNextSlot(masterId, bogusId)
        }
    }

    @Test
    fun `findNextSlot skips DAY_OFF returns next available day`() {
        val profile = testProfile()
        // Schedule Monday+Tuesday
        val mondaySched = mondaySchedule(profile)
        val tuesdaySched = MasterSchedule(
            master = profile,
            dayOfWeek = DayOfWeek.TUESDAY,
            startTime = LocalTime.of(9, 0),
            endTime = LocalTime.of(18, 0),
        )
        setId(tuesdaySched, UUID.randomUUID())

        val dayOff = MasterScheduleException(
            master = profile,
            exceptionDate = LocalDate.of(2026, 3, 16), // Monday
            type = ScheduleExceptionType.DAY_OFF,
        )
        setupStandalone(
            profile = profile,
            schedules = listOf(mondaySched, tuesdaySched),
            exceptions = listOf(dayOff),
        )

        val result = nextSlotService.findNextSlot(masterId, null)
        assertNotNull(result)
        assertEquals(LocalDate.of(2026, 3, 17), result!!.startsAt.atZone(ZoneOffset.UTC).toLocalDate())
    }

    @Test
    fun `findNextSlot CUSTOM_HOURS used`() {
        val profile = testProfile()
        val customHours = MasterScheduleException(
            master = profile,
            exceptionDate = LocalDate.of(2026, 3, 16),
            type = ScheduleExceptionType.CUSTOM_HOURS,
            startTime = LocalTime.of(14, 0),
            endTime = LocalTime.of(16, 0),
        )
        setupStandalone(profile = profile, exceptions = listOf(customHours))

        val result = nextSlotService.findNextSlot(masterId, null)
        assertNotNull(result)
        assertEquals(Instant.parse("2026-03-16T14:00:00Z"), result!!.startsAt)
    }

    @Test
    fun `findNextSlot invalid timezone returns null`() {
        val profile = testProfile(timezone = "Invalid/Timezone")
        setupStandalone(profile = profile)
        val result = nextSlotService.findNextSlot(masterId, null)
        assertNull(result)
    }

    @Test
    fun `findNextSlot buffer respected`() {
        val profile = testProfile(bufferMinutes = 30)
        val svc = testService(durationMinutes = 60, master = profile)

        // Booking from 09:00-10:00, buffer 30 min → blocks until 10:30
        val booking = com.qleex.bookings.entity.Booking(
            client = testUser(),
            master = profile,
            service = svc,
            startsAt = Instant.parse("2026-03-16T09:00:00Z"),
            endsAt = Instant.parse("2026-03-16T10:00:00Z"),
            status = BookingStatus.CONFIRMED,
            servicePriceSnapshotKopecks = 200000,
            depositPercentSnapshot = 20,
        )
        setId(booking, UUID.randomUUID())

        setupStandalone(profile = profile, services = listOf(svc), bookings = listOf(booking))

        val result = nextSlotService.findNextSlot(masterId, null)
        assertNotNull(result)
        // First free slot after buffer: 10:30 (booking ends 10:00 + 30 min buffer)
        assertTrue(result!!.startsAt >= Instant.parse("2026-03-16T10:30:00Z"))
    }

    @Test
    fun `findNextSlotBatch returns results for multiple masters`() {
        val profile1 = testProfile()
        val svc1 = testService(master = profile1)
        val sched1 = mondaySchedule(profile1)

        val masterId2 = UUID.fromString("00000000-0000-0000-0000-000000000011")
        val masterUser2 = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
        val profile2 = MasterProfile(user = masterUser2, displayName = "Test2", city = "Moscow", timezone = "UTC")
        setId(profile2, masterId2)

        whenever(masterScheduleRepository.findAllByMasterIdIn(any()))
            .thenReturn(listOf(sched1)) // only master1 has schedule
        whenever(masterScheduleExceptionRepository.findAllByMasterIdInAndExceptionDateBetween(any(), any(), any()))
            .thenReturn(emptyList())
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any()))
            .thenReturn(emptyList())

        val result = nextSlotService.findNextSlotBatch(
            masterIds = listOf(masterId, masterId2),
            servicesByMaster = mapOf(
                masterId to listOf(svc1),
                masterId2 to emptyList(), // no services
            ),
            timezones = mapOf(masterId to "UTC", masterId2 to "UTC"),
            vacations = mapOf(
                masterId to (null to null),
                masterId2 to (null to null),
            ),
            buffers = mapOf(masterId to 0, masterId2 to 0),
            slotSteps = mapOf(masterId to 15, masterId2 to 15),
            slotTypes = mapOf(masterId to SlotType.FIXED, masterId2 to SlotType.FIXED),
        )

        assertNotNull(result[masterId])
        assertNull(result[masterId2]) // no services → null
    }
}
