package com.qleex.integration

import com.qleex.bookings.BookingQueryService
import com.qleex.bookings.BookingService
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

class BookingReadContractTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var bookingService: BookingService

    @Autowired
    lateinit var bookingQueryService: BookingQueryService

    @Autowired
    lateinit var bookingRepository: BookingRepository

    @Autowired
    lateinit var slotAvailabilityService: SlotAvailabilityService

    private lateinit var setup: MasterSetup

    private val monday: LocalDate = LocalDate.now()
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))

    private val moscowZone: ZoneId = ZoneId.of("Europe/Moscow")

    @BeforeEach
    fun setUp() {
        setup = setupMasterWithSchedule()
    }

    // ── 1. client sees only own bookings ────────────────────────────────

    @Test
    fun `client sees only own bookings`() {
        val client2 = userRepository.save(User(role = Role.CLIENT))

        // 2 bookings for setup.clientUser
        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = monday.atTime(10, 0).atZone(moscowZone).toInstant(),
            ),
        )
        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = monday.atTime(11, 0).atZone(moscowZone).toInstant(),
            ),
        )

        // 1 booking for client2
        bookingService.createBooking(
            client2,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = monday.atTime(12, 0).atZone(moscowZone).toInstant(),
            ),
        )

        val myBookings = bookingQueryService.getMyBookings(setup.clientUser)
        assertEquals(2, myBookings.size, "Client should see only their own 2 bookings")
        assertTrue(myBookings.all { it.clientId == setup.clientUser.id }, "All bookings should belong to the client")
    }

    // ── 2. master sees only own master bookings ─────────────────────────

    @Test
    fun `master sees only own master bookings`() {
        // Create a booking for our master
        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = monday.atTime(10, 0).atZone(moscowZone).toInstant(),
            ),
        )

        val masterBookings = bookingQueryService.getMyBookings(setup.masterUser)
        assertEquals(1, masterBookings.size, "Master should see exactly 1 booking")
        assertEquals(setup.masterId, masterBookings[0].masterId, "Booking should belong to the master")
    }

    // ── 3. booking detail includes nested DTOs ──────────────────────────

    @Test
    fun `booking detail includes nested DTOs`() {
        val created = bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = monday.atTime(10, 0).atZone(moscowZone).toInstant(),
            ),
        )

        val detail = bookingQueryService.getBooking(setup.clientUser, created.id)

        assertNotNull(detail.master, "Booking should include master DTO")
        assertNotNull(detail.master.displayName, "Master displayName should be non-null")
        assertNotNull(detail.service, "Booking should include service DTO")
        assertNotNull(detail.service.title, "Service title should be non-null")
        assertTrue(detail.service.durationMinutes > 0, "Service duration should be positive")
        assertTrue(detail.service.price > 0, "Service price should be positive")
    }

    // ── 4. slot listed as available is bookable ─────────────────────────

    @Test
    fun `slot listed as available is bookable`() {
        val slots = slotAvailabilityService.getAvailableSlots(
            setup.masterId,
            monday,
            listOf(setup.serviceId),
        )
        assertTrue(slots.isNotEmpty(), "There should be available slots on a scheduled day")

        val firstSlot = slots.first()

        // Booking the first available slot should not throw
        val booking = bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = firstSlot.startsAt,
            ),
        )
        assertNotNull(booking.id, "Booking for an available slot should succeed")
        assertEquals(firstSlot.startsAt, booking.startsAt, "Booking should start at the slot start time")
    }

    // ── 5. unavailable slot rejects booking ─────────────────────────────

    @Test
    fun `unavailable slot rejects booking`() {
        val slotTime = monday.atTime(10, 0).atZone(moscowZone).toInstant()

        // Occupy the slot with a booking
        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = slotTime,
            ),
        )

        // Verify the slot is no longer listed as available
        val slots = slotAvailabilityService.getAvailableSlots(
            setup.masterId,
            monday,
            listOf(setup.serviceId),
        )
        val occupiedSlotPresent = slots.any { it.startsAt == slotTime }
        assertTrue(!occupiedSlotPresent, "Occupied slot should not appear in available slots")

        // A second client trying to book the same slot should be rejected
        val client2 = userRepository.save(User(role = Role.CLIENT))
        assertThrows<BusinessRuleException> {
            bookingService.createBooking(
                client2,
                CreateBookingDto(
                    masterId = setup.masterId,
                    serviceId = setup.serviceId,
                    startsAt = slotTime,
                ),
            )
        }
    }
}
