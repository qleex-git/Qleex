package com.qleex.integration

import com.qleex.bookings.BookingService
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.masters.enums.DayOfWeek
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

class AvailableSlotsIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var bookingService: BookingService

    @Autowired
    lateinit var slotAvailabilityService: SlotAvailabilityService

    private val monday: LocalDate = LocalDate.now()
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY))

    @Test
    fun `slots exclude booked time in Europe Moscow timezone`() {
        val setup = setupMasterWithSchedule(
            timezone = "Europe/Moscow",
            startTime = LocalTime.of(9, 0),
            endTime = LocalTime.of(12, 0),
            serviceDurationMinutes = 60,
        )

        val moscowZone = ZoneId.of("Europe/Moscow")
        val bookedAt = monday.atTime(10, 0).atZone(moscowZone).toInstant()

        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = bookedAt,
            ),
        )

        val slots = slotAvailabilityService.getAvailableSlots(setup.masterId, monday, listOf(setup.serviceId))

        assertEquals(2, slots.size, "Expected 2 available slots (09:00 and 11:00), got ${slots.size}")

        val expectedSlot1Start = monday.atTime(9, 0).atZone(moscowZone).toInstant()
        val expectedSlot2Start = monday.atTime(11, 0).atZone(moscowZone).toInstant()

        assertEquals(expectedSlot1Start, slots[0].startsAt, "First slot should start at 09:00 Moscow")
        assertEquals(expectedSlot2Start, slots[1].startsAt, "Second slot should start at 11:00 Moscow")

        val bookedSlotPresent = slots.any { it.startsAt == bookedAt }
        assertTrue(!bookedSlotPresent, "Booked 10:00 slot should not appear in available slots")
    }

    @Test
    fun `slots generated in master timezone`() {
        // City "Moscow" resolves to timezone "Europe/Moscow" via CityRegistry
        val setup = setupMasterWithSchedule(
            startTime = LocalTime.of(9, 0),
            endTime = LocalTime.of(11, 0),
            serviceDurationMinutes = 60,
        )

        val slots = slotAvailabilityService.getAvailableSlots(setup.masterId, monday, listOf(setup.serviceId))

        // With 15-min slot stepping: 9:00, 9:15, 9:30, 9:45, 10:00 = 5 slots
        assertEquals(5, slots.size, "Expected 5 available slots (15-min stepping), got ${slots.size}")

        val moscowZone = ZoneId.of("Europe/Moscow")
        val expectedFirst = monday.atTime(9, 0).atZone(moscowZone).toInstant()
        val expectedLast = monday.atTime(10, 0).atZone(moscowZone).toInstant()

        assertEquals(expectedFirst, slots[0].startsAt, "First slot should be at 09:00 Moscow time")
        assertEquals(expectedLast, slots[4].startsAt, "Last slot should be at 10:00 Moscow time")
    }

    @Test
    fun `no slots on unscheduled day`() {
        val setup = setupMasterWithSchedule(dayOfWeek = DayOfWeek.MONDAY)

        val tuesday = monday.plusDays(1)
        val slots = slotAvailabilityService.getAvailableSlots(setup.masterId, tuesday, listOf(setup.serviceId))

        assertTrue(slots.isEmpty(), "Expected no slots on Tuesday when only Monday is scheduled, got ${slots.size}")
    }
}
