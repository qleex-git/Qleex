package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.SlotType
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.entity.SalonMasterSchedule
import com.qleex.salons.entity.SalonMasterService
import com.qleex.salons.entity.SalonService
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleExceptionRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonMasterTimeBlockRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * «Шаг записи» + «тип слотов» for SALON masters (V84 / V85).
 *
 * Guards the property the individual-master fix was about: the grid a salon master's
 * slots are computed on must come from that salon master's own row, never from the
 * engine default and never from the salon owner's profile. Salon masters reach the
 * engine through exactly ONE function — [SlotAvailabilityService.getAvailableSlotsForSalonMaster]
 * — so proving it here proves it for every salon surface (public /slots, the salon
 * catalog's "any master" aggregation, cross-master recovery).
 */
@ExtendWith(MockitoExtension::class)
class SalonMasterSlotGridTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var salonMasterScheduleRepository: SalonMasterScheduleRepository

    @Mock lateinit var salonMasterServiceRepository: SalonMasterServiceRepository

    @Mock lateinit var salonMasterExceptionRepository: SalonMasterScheduleExceptionRepository

    @Mock lateinit var salonMasterTimeBlockRepository: SalonMasterTimeBlockRepository

    private lateinit var service: SlotAvailabilityService

    // 2026-03-16 is a Monday; "now" sits well before the working window so the
    // 30-minute lead-time floor never trims the head of the day.
    private val fixedClock = Clock.fixed(Instant.parse("2026-03-16T00:00:00Z"), ZoneOffset.UTC)
    private val date = LocalDate.of(2026, 3, 16)

    private val ownerUserId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val salonMasterId = UUID.fromString("00000000-0000-0000-0000-0000000000b1")
    private val salonServiceId = UUID.fromString("00000000-0000-0000-0000-0000000000c1")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    @BeforeEach
    fun setUp() {
        service = SlotAvailabilityService(
            masterProfileRepository,
            mock<MasterScheduleRepository>(),
            mock<MasterScheduleExceptionRepository>(),
            bookingRepository,
            mock<MasterTimeBlockRepository>(),
            mock<ServiceBundleResolver>(),
            SlotEngine(fixedClock),
            salonMasterRepository,
            salonMasterScheduleRepository,
            salonMasterServiceRepository,
            salonMasterExceptionRepository,
            salonMasterTimeBlockRepository,
            mock<com.qleex.masters.RecurringBreakExpander>(),
            fixedClock,
        )
    }

    /**
     * Wires one salon master with a 09:00-13:00 Monday window and one 60-minute
     * service, then returns the slots the engine produces.
     *
     * @param ownerStepMinutes the SALON OWNER's step — deliberately different from the
     *   salon master's, so a test fails loudly if the owner's cadence ever leaks in.
     */
    private fun slotsFor(
        stepMinutes: Int,
        slotType: SlotType = SlotType.FIXED,
        bufferMinutes: Int = 0,
        bookings: List<Pair<String, String>> = emptyList(),
        ownerStepMinutes: Int = 5,
    ): List<Instant> {
        val owner = testUser(id = ownerUserId, role = Role.MASTER)
        val salon = Salon(name = "Salon", owner = owner)
        val salonMaster = SalonMaster(
            salon = salon,
            displayName = "Salon Master",
            bufferMinutes = bufferMinutes,
            slotStepMinutes = stepMinutes,
            slotType = slotType,
        )
        setId(salonMaster, salonMasterId)

        val catalogService = SalonService(salon = salon, name = "Стрижка", priceKopecks = 300_000L, durationMinutes = 60)
        setId(catalogService, salonServiceId)
        val assignment = SalonMasterService(salonMaster = salonMaster, salonService = catalogService)

        val ownerProfile = MasterProfile(
            user = owner,
            displayName = "Owner",
            city = "Москва",
            timezone = "UTC",
        ).apply {
            slotStepMinutes = ownerStepMinutes
            this.slotType = SlotType.PACKED // owner's own preference — must NOT leak either
        }

        // Built BEFORE the stubbing block: creating a mock inside a `whenever(...)`
        // argument is nested stubbing and Mockito rejects it (UnfinishedStubbingException).
        val bookingSlices = bookings.map { (from, to) -> bookingAt(from, to) }

        whenever(salonMasterRepository.findById(salonMasterId)).thenReturn(Optional.of(salonMaster))
        whenever(salonMasterServiceRepository.findAllBySalonMasterIdAndIsActiveTrue(salonMasterId))
            .thenReturn(listOf(assignment))
        whenever(masterProfileRepository.findByUserId(ownerUserId)).thenReturn(ownerProfile)
        whenever(salonMasterScheduleRepository.findAllBySalonMasterId(salonMasterId)).thenReturn(
            listOf(
                SalonMasterSchedule(
                    salonMaster = salonMaster,
                    dayOfWeek = DayOfWeek.MONDAY,
                    startTime = LocalTime.of(9, 0),
                    endTime = LocalTime.of(13, 0),
                ),
            ),
        )
        whenever(salonMasterExceptionRepository.findBySalonMasterIdAndExceptionDate(eq(salonMasterId), any()))
            .thenReturn(null)
        whenever(salonMasterTimeBlockRepository.findOverlappingRange(eq(salonMasterId), any(), any()))
            .thenReturn(emptyList())
        whenever(bookingRepository.findBySalonMasterInRange(eq(salonMasterId), any(), any()))
            .thenReturn(bookingSlices)

        return service.getAvailableSlotsForSalonMaster(salonMasterId, date, salonServiceId)
            .map { it.startsAt }
    }

    private fun bookingAt(from: String, to: String): Booking {
        val booking = mock<Booking>()
        whenever(booking.startsAt).thenReturn(Instant.parse(from))
        whenever(booking.endsAt).thenReturn(Instant.parse(to))
        return booking
    }

    // ── «Шаг записи» (V84) ───────────────────────────────────────────────────

    @Test
    fun `a salon master's slots are stepped by the salon master's own slotStepMinutes`() {
        // 09:00-13:00, 60-min service, step 60 → 09:00, 10:00, 11:00, 12:00.
        assertEquals(
            listOf("09:00", "10:00", "11:00", "12:00").map { Instant.parse("2026-03-16T$it:00Z") },
            slotsFor(stepMinutes = 60),
        )

        // Same master, step 30 → the 30-minute grid. Neither list is the owner's step-5
        // grid, which would have produced 09:00, 09:05, 09:10 …
        val step30 = slotsFor(stepMinutes = 30)
        assertEquals(7, step30.size)
        assertEquals(Instant.parse("2026-03-16T09:30:00Z"), step30[1])
        assertTrue(step30.all { it.atZone(ZoneOffset.UTC).minute % 30 == 0 })
    }

    @Test
    fun `the default salon step of 15 reproduces the grid the salon path used before V84`() {
        // The column defaults to 15 — exactly the engine-wide constant the salon path
        // fell back to before it had a step of its own, so no existing salon master's
        // slot list moves.
        val defaulted = slotsFor(stepMinutes = 15)
        assertEquals(13, defaulted.size) // 09:00 … 12:00 by 15 min
        assertEquals(Instant.parse("2026-03-16T09:00:00Z"), defaulted.first())
        assertEquals(Instant.parse("2026-03-16T09:15:00Z"), defaulted[1])
        assertEquals(Instant.parse("2026-03-16T12:00:00Z"), defaulted.last())
        assertEquals(15L, SlotEngine.DEFAULT_SLOT_STEP_MINUTES)
    }

    // ── «Тип слотов» (V85) ───────────────────────────────────────────────────

    @Test
    fun `a salon master's slotType drives which starts are enumerated`() {
        val booked = listOf("2026-03-16T09:00:00Z" to "2026-03-16T09:45:00Z")

        // FIXED: the 60-minute grid minus everything the booking blocks.
        assertEquals(
            listOf("10:00", "11:00", "12:00").map { Instant.parse("2026-03-16T$it:00Z") },
            slotsFor(stepMinutes = 60, slotType = SlotType.FIXED, bookings = booked),
        )

        // PACKED: the window start (blocked by the booking) plus the booking's end →
        // 09:45, a start the 60-minute grid cannot express. The day packs flush.
        assertEquals(
            listOf(Instant.parse("2026-03-16T09:45:00Z")),
            slotsFor(stepMinutes = 60, slotType = SlotType.PACKED, bookings = booked),
        )
    }

    @Test
    fun `PACKED anchors on booking end plus the salon master's buffer`() {
        val booked = listOf("2026-03-16T09:00:00Z" to "2026-03-16T09:45:00Z")

        // 15-minute cleanup buffer → the first legal start is 10:00, not 09:45.
        assertEquals(
            listOf(Instant.parse("2026-03-16T10:00:00Z")),
            slotsFor(stepMinutes = 60, slotType = SlotType.PACKED, bufferMinutes = 15, bookings = booked),
        )
    }

    @Test
    fun `PACKED on an empty window offers exactly the window start`() {
        assertEquals(
            listOf(Instant.parse("2026-03-16T09:00:00Z")),
            slotsFor(stepMinutes = 60, slotType = SlotType.PACKED),
        )
    }

    @Test
    fun `salon FIXED is the default and matches the pre-type behaviour exactly`() {
        val booked = listOf("2026-03-16T10:00:00Z" to "2026-03-16T11:00:00Z")
        val explicitFixed = slotsFor(stepMinutes = 30, slotType = SlotType.FIXED, bookings = booked)
        val defaulted = slotsFor(stepMinutes = 30, bookings = booked)
        assertEquals(explicitFixed, defaulted)
        assertEquals(SlotType.FIXED, SalonMaster(salon = mock(), displayName = "x").slotType)
    }
}
