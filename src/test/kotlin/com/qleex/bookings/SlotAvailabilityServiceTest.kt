package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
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
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class SlotAvailabilityServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var timeBlockRepository: MasterTimeBlockRepository

    @Mock lateinit var serviceBundleResolver: ServiceBundleResolver

    @Mock private lateinit var recurringBreakExpander: com.qleex.masters.RecurringBreakExpander

    private lateinit var slotEngine: SlotEngine
    private lateinit var slotAvailabilityService: SlotAvailabilityService

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun testMasterProfile(timezone: String = "UTC"): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = timezone)
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    @BeforeEach
    fun setUp() {
        slotEngine = SlotEngine(fixedClock)
        slotAvailabilityService = SlotAvailabilityService(
            masterProfileRepository, masterScheduleRepository, masterScheduleExceptionRepository,
            bookingRepository, timeBlockRepository, serviceBundleResolver, slotEngine,
            salonMasterRepository = mock(), salonMasterScheduleRepository = mock(), salonMasterServiceRepository = mock(),
            salonMasterExceptionRepository = mock(), salonMasterTimeBlockRepository = mock(),
            recurringBreakExpander, fixedClock,
        )
    }

    // ── getAvailableSlots ────────────────────────────────────────────────────

    @Test
    fun `getAvailableSlots returns available slots`() {
        val master = testMasterProfile()
        val ms = testMasterService(master).apply { durationMinutes = 30 }
        val date = LocalDate.of(2025, 6, 2) // Monday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), 30 * 60L, ms.priceKopecks),
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(12, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        // 10:00-12:00 with 30 min service, 15 min step = 7 slots
        assertEquals(7, slots.size)
        assertEquals(Instant.parse("2025-06-02T10:00:00Z"), slots[0].startsAt)
        assertEquals(Instant.parse("2025-06-02T10:30:00Z"), slots[0].endsAt)
        assertEquals(Instant.parse("2025-06-02T11:30:00Z"), slots[6].startsAt)
    }

    @Test
    fun `getAvailableSlots excludes occupied slots`() {
        val master = testMasterProfile()
        val ms = testMasterService(master).apply { durationMinutes = 60 }
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), 60 * 60L, ms.priceKopecks),
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(13, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        val existingBooking = Booking(
            client = clientUser, master = master, service = ms,
            startsAt = Instant.parse("2025-06-02T11:00:00Z"),
            endsAt = Instant.parse("2025-06-02T12:00:00Z"),
        ).also { setId(it, UUID.randomUUID()) }
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(existingBooking))

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        assertEquals(2, slots.size)
        assertEquals(Instant.parse("2025-06-02T10:00:00Z"), slots[0].startsAt)
        assertEquals(Instant.parse("2025-06-02T12:00:00Z"), slots[1].startsAt)
    }

    @Test
    fun `getAvailableSlots returns empty when no schedule for day`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val date = LocalDate.of(2025, 6, 1) // Sunday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks),
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        assertTrue(slots.isEmpty())
    }

    @Test
    fun `getAvailableSlots throws BusinessRuleException for invalid timezone`() {
        val master = testMasterProfile(timezone = "Invalid/Zone")
        val ms = testMasterService(master)
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks),
        )

        assertThrows(BusinessRuleException::class.java) {
            slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))
        }
    }

    @Test
    fun `getAvailableSlots handles midnight boundary across timezones`() {
        val master = testMasterProfile(timezone = "America/New_York")
        val ms = testMasterService(master).apply { durationMinutes = 60 }
        val date = LocalDate.of(2025, 6, 2) // Monday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), 60 * 60L, ms.priceKopecks),
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(20, 0), endTime = LocalTime.of(23, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        assertEquals(9, slots.size)
        assertEquals(Instant.parse("2025-06-03T00:00:00Z"), slots[0].startsAt)
        assertEquals(Instant.parse("2025-06-03T00:15:00Z"), slots[1].startsAt)
        assertEquals(Instant.parse("2025-06-03T02:00:00Z"), slots[8].startsAt)
    }

    // ── assertBookable ───────────────────────────────────────────────────────

    @Test
    fun `assertBookable succeeds for valid slot`() {
        val master = testMasterProfile(timezone = "UTC")
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")
        val endsAt = Instant.parse("2025-06-02T11:00:00Z")

        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(timeBlockRepository.existsOverlapping(eq(masterId), any(), any())).thenReturn(false)

        assertDoesNotThrow {
            slotAvailabilityService.assertBookable(master, startsAt, endsAt)
        }
    }

    @Test
    fun `assertBookable throws when slot overlaps existing booking`() {
        val master = testMasterProfile(timezone = "UTC")
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")
        val endsAt = Instant.parse("2025-06-02T11:00:00Z")

        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        val existingBooking = Booking(
            client = clientUser, master = master, service = ms,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        ).also { setId(it, UUID.randomUUID()) }
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(existingBooking))

        val ex = assertThrows(BusinessRuleException::class.java) {
            slotAvailabilityService.assertBookable(master, startsAt, endsAt)
        }
        assertEquals("Выбранный временной слот уже занят", ex.message)
    }

    @Test
    fun `assertBookable throws when outside working hours`() {
        val master = testMasterProfile(timezone = "UTC")
        val startsAt = Instant.parse("2025-06-02T06:00:00Z")
        val endsAt = Instant.parse("2025-06-02T07:00:00Z")

        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            slotAvailabilityService.assertBookable(master, startsAt, endsAt)
        }
        assertEquals("Выбранное время вне рабочих часов мастера", ex.message)
    }

    // ── public-visibility gate (Phase 1) ──────────────────────────────────────

    @Test
    fun `getAvailableSlots 404s a PAUSED master`() {
        val master = testMasterProfile().apply {
            moderationStatus = com.qleex.masters.enums.MasterModerationStatus.PAUSED
        }
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        assertThrows(com.qleex.common.exception.NotFoundException::class.java) {
            slotAvailabilityService.getAvailableSlots(masterId, LocalDate.of(2025, 6, 2), listOf(serviceId))
        }
    }

    @Test
    fun `getAvailableSlots 404s a master whose account is BANNED`() {
        val banned = testUser(id = masterUserId, role = Role.MASTER, status = com.qleex.users.enums.UserStatus.BANNED)
        val master = MasterProfile(user = banned, displayName = "M", city = "Moscow", timezone = "UTC")
        setId(master, masterId)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        assertThrows(com.qleex.common.exception.NotFoundException::class.java) {
            slotAvailabilityService.getAvailableSlots(masterId, LocalDate.of(2025, 6, 2), listOf(serviceId))
        }
    }
}
