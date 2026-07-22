package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.entity.SalonMasterSchedule
import com.qleex.salons.entity.SalonMasterScheduleException
import com.qleex.salons.entity.SalonMasterTimeBlock
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleExceptionRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonMasterTimeBlockRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Write-path ↔ read-path parity for SALON masters.
 *
 * `getAvailableSlotsForSalonMaster` reads the SALON MASTER's schedule, exceptions,
 * vacation, buffer and time blocks (V84/V85 note in [SlotAvailabilityService]).
 * Before this test existed the write path validated the salon OWNER's calendar
 * instead — so a slot the catalog honestly offered could be rejected, and a time
 * the salon master does not work could be booked.
 *
 * These tests pin the two directions of that divergence.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SalonMasterAssertBookableTest {

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var timeBlockRepository: MasterTimeBlockRepository

    @Mock lateinit var salonMasterScheduleRepository: SalonMasterScheduleRepository

    @Mock lateinit var salonMasterExceptionRepository: SalonMasterScheduleExceptionRepository

    @Mock lateinit var salonMasterTimeBlockRepository: SalonMasterTimeBlockRepository

    private lateinit var service: SlotAvailabilityService

    // 2026-03-15 is a SUNDAY, 2026-03-16 a Monday.
    private val fixedClock = Clock.fixed(Instant.parse("2026-03-10T00:00:00Z"), ZoneOffset.UTC)
    private val sunday = LocalDate.of(2026, 3, 15)

    private val ownerUserId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val ownerProfileId = UUID.fromString("00000000-0000-0000-0000-0000000000a2")
    private val salonMasterId = UUID.fromString("00000000-0000-0000-0000-0000000000b1")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val ownerUser = testUser(id = ownerUserId, role = Role.MASTER)
    private val salon = Salon(name = "Salon", owner = ownerUser)

    private lateinit var owner: MasterProfile
    private lateinit var salonMaster: SalonMaster

    @BeforeEach
    fun setUp() {
        service = SlotAvailabilityService(
            mock<MasterProfileRepository>(),
            masterScheduleRepository,
            masterScheduleExceptionRepository,
            bookingRepository,
            timeBlockRepository,
            mock<ServiceBundleResolver>(),
            SlotEngine(fixedClock),
            mock<SalonMasterRepository>(),
            salonMasterScheduleRepository,
            mock<SalonMasterServiceRepository>(),
            salonMasterExceptionRepository,
            salonMasterTimeBlockRepository,
            mock<com.qleex.masters.RecurringBreakExpander>(),
            fixedClock,
        )

        owner = MasterProfile(user = ownerUser, displayName = "Owner", city = "Москва", timezone = "UTC")
        setId(owner, ownerProfileId)

        salonMaster = SalonMaster(salon = salon, displayName = "Salon Master")
        setId(salonMaster, salonMasterId)

        // The SALON MASTER works Sunday 09:00-13:00. The OWNER has no weekly schedule
        // on that day at all (their own chair is closed on Sundays) — the mocks below
        // return an empty owner schedule, which is what the old write path tripped on.
        whenever(salonMasterScheduleRepository.findAllBySalonMasterId(salonMasterId)).thenReturn(
            listOf(
                SalonMasterSchedule(
                    salonMaster = salonMaster,
                    dayOfWeek = DayOfWeek.SUNDAY,
                    startTime = LocalTime.of(9, 0),
                    endTime = LocalTime.of(13, 0),
                ),
            ),
        )
    }

    private fun at(time: String): Instant = Instant.parse("2026-03-15T$time:00Z")

    private fun assertBookableSunday(from: String, to: String) =
        service.assertBookable(owner, at(from), at(to), salonMaster = salonMaster)

    // ── the divergence, direction 1: honestly-offered slot must be bookable ──

    @Test
    fun `a slot inside the SALON MASTER's window is bookable even when the owner does not work that day`() {
        assertDoesNotThrow { assertBookableSunday("10:00", "11:00") }
    }

    // ── the divergence, direction 2: outside the salon master's hours must reject ──

    @Test
    fun `a time inside the OWNER's window but outside the salon master's window is rejected`() {
        // Owner works Sunday 09:00-20:00 — but the salon master stops at 13:00.
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(eq(ownerProfileId), eq(DayOfWeek.SUNDAY)))
            .thenReturn(
                listOf(
                    com.qleex.masters.entity.MasterSchedule(
                        master = owner,
                        dayOfWeek = DayOfWeek.SUNDAY,
                        startTime = LocalTime.of(9, 0),
                        endTime = LocalTime.of(20, 0),
                    ),
                ),
            )

        val ex = assertThrows<BusinessRuleException> { assertBookableSunday("17:00", "18:00") }
        assertEquals("Выбранное время вне рабочих часов мастера салона", ex.message)
    }

    @Test
    fun `a booking crossing the salon master's window end is rejected`() {
        val ex = assertThrows<BusinessRuleException> { assertBookableSunday("12:30", "13:30") }
        assertEquals("Выбранное время вне рабочих часов мастера салона", ex.message)
    }

    // ── the rest of the salon master's OWN calendar ─────────────────────────

    @Test
    fun `the salon master's DAY_OFF exception rejects`() {
        whenever(salonMasterExceptionRepository.findBySalonMasterIdAndExceptionDate(salonMasterId, sunday))
            .thenReturn(
                SalonMasterScheduleException(
                    salonMaster = salonMaster,
                    exceptionDate = sunday,
                    type = ScheduleExceptionType.DAY_OFF,
                ),
            )

        val ex = assertThrows<BusinessRuleException> { assertBookableSunday("10:00", "11:00") }
        assertEquals("У мастера салона выходной в этот день", ex.message)
    }

    @Test
    fun `the salon master's CUSTOM_HOURS exception replaces the weekly window`() {
        whenever(salonMasterExceptionRepository.findBySalonMasterIdAndExceptionDate(salonMasterId, sunday))
            .thenReturn(
                SalonMasterScheduleException(
                    salonMaster = salonMaster,
                    exceptionDate = sunday,
                    type = ScheduleExceptionType.CUSTOM_HOURS,
                    startTime = LocalTime.of(15, 0),
                    endTime = LocalTime.of(19, 0),
                ),
            )

        // Inside the weekly window but outside the exception → rejected.
        assertThrows<BusinessRuleException> { assertBookableSunday("10:00", "11:00") }
        // Inside the exception window → allowed.
        assertDoesNotThrow { assertBookableSunday("16:00", "17:00") }
    }

    @Test
    fun `the salon master's vacation rejects`() {
        salonMaster.vacationStart = LocalDate.of(2026, 3, 14)
        salonMaster.vacationEnd = LocalDate.of(2026, 3, 20)

        val ex = assertThrows<BusinessRuleException> { assertBookableSunday("10:00", "11:00") }
        assertEquals("Мастер салона в отпуске в этот день", ex.message)
    }

    @Test
    fun `a time block on the salon master rejects`() {
        whenever(salonMasterTimeBlockRepository.findOverlappingRange(eq(salonMasterId), any(), any()))
            .thenReturn(
                listOf(
                    SalonMasterTimeBlock(
                        salonMaster = salonMaster,
                        startsAt = at("10:30"),
                        endsAt = at("11:30"),
                    ),
                ),
            )

        val ex = assertThrows<BusinessRuleException> { assertBookableSunday("10:00", "11:00") }
        assertEquals("Это время заблокировано мастером салона", ex.message)
    }

    @Test
    fun `an existing booking of the SAME salon master rejects, buffer included`() {
        salonMaster.bufferMinutes = 15
        val existing = mock<Booking>()
        whenever(existing.startsAt).thenReturn(at("09:00"))
        whenever(existing.endsAt).thenReturn(at("10:00"))
        whenever(bookingRepository.findBySalonMasterInRange(eq(salonMasterId), any(), any()))
            .thenReturn(listOf(existing))

        // 10:00 start would be free without the buffer; the salon master's 15-minute
        // cleanup buffer pushes the first legal start to 10:15.
        val ex = assertThrows<BusinessRuleException> { assertBookableSunday("10:00", "11:00") }
        assertEquals("Выбранный временной слот уже занят", ex.message)

        assertDoesNotThrow { assertBookableSunday("10:15", "11:15") }
    }

    @Test
    fun `excludeBookingId lets the booking being moved out of its own way`() {
        val bookingId = UUID.fromString("00000000-0000-0000-0000-0000000000c9")
        val existing = mock<Booking>()
        whenever(existing.id).thenReturn(bookingId)
        whenever(existing.startsAt).thenReturn(at("10:00"))
        whenever(existing.endsAt).thenReturn(at("11:00"))
        whenever(bookingRepository.findBySalonMasterInRange(eq(salonMasterId), any(), any()))
            .thenReturn(listOf(existing))

        assertThrows<BusinessRuleException> { assertBookableSunday("10:00", "11:00") }
        assertDoesNotThrow {
            service.assertBookable(
                owner, at("10:00"), at("11:00"),
                excludeBookingId = bookingId, salonMaster = salonMaster,
            )
        }
    }

    // ── separate calendars (V86) ────────────────────────────────────────────

    @Test
    fun `the owner's own appointment does not block their employee's booking`() {
        // Was pinned the other way round: `no_master_double_booking` keyed on master_id
        // alone, so the owner's personal 10:00 appointment made the salon master's 10:00
        // unbookable — even though they are two different physical people, and the read
        // path (getAvailableSlotsForSalonMaster, which never looks at the owner's chair)
        // offered that very slot. V86 scopes both the constraint and this read to
        // `salon_master_id IS NULL`.
        val ownerBooking = mock<Booking>()
        whenever(ownerBooking.startsAt).thenReturn(at("10:00"))
        whenever(ownerBooking.endsAt).thenReturn(at("11:00"))
        whenever(
            bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(ownerProfileId), any(), any(), any()),
        ).thenReturn(listOf(ownerBooking))

        assertDoesNotThrow { assertBookableSunday("10:00", "11:00") }
    }

    @Test
    fun `the salon path never consults the owner's personal calendar at all`() {
        // Structural guard: any future re-introduction of an owner-level occupancy read on
        // the salon path re-creates the offered-then-refused defect. The salon master's own
        // context (findBySalonMasterInRange) is the single occupancy source here.
        assertDoesNotThrow { assertBookableSunday("10:00", "11:00") }

        verify(bookingRepository, never())
            .findPersonalNonCancelledForMasterOnDay(eq(ownerProfileId), any(), any(), any())
        verify(bookingRepository, never())
            .findNonCancelledForMasterOnDay(eq(ownerProfileId), any(), any(), any())
        verify(timeBlockRepository, never()).existsOverlapping(eq(ownerProfileId), any(), any())
    }

    // ── owner-level rules that must SURVIVE the split ───────────────────────

    @Test
    fun `the individual-master path is untouched when no salon master is passed`() {
        // No owner schedule stubbed → the owner's own calendar still governs.
        val ex = assertThrows<BusinessRuleException> {
            service.assertBookable(owner, at("10:00"), at("11:00"))
        }
        assertEquals("Выбранное время вне рабочих часов мастера", ex.message)
    }
}
