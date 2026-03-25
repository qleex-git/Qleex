package com.qleex.integration

import com.qleex.bookings.BookingQueryService
import com.qleex.bookings.BookingService
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.enums.DayOfWeek as QleeDay
import com.qleex.test.QueryCountAssert
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

class BookingQueryPerformanceTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var bookingService: BookingService

    @Autowired
    lateinit var bookingQueryService: BookingQueryService

    @Autowired
    lateinit var bookingRepository: BookingRepository

    @Autowired
    lateinit var slotAvailabilityService: SlotAvailabilityService

    @Autowired
    lateinit var entityManagerFactory: EntityManagerFactory

    @Autowired
    lateinit var entityManager: EntityManager

    private lateinit var setup: MasterSetup
    private lateinit var qa: QueryCountAssert

    private val baseMonday: LocalDate = LocalDate.now()
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))

    @BeforeEach
    fun setUp() {
        // Wide schedule across all weekdays to fit many bookings
        setup = setupMasterWithSchedule(
            startTime = LocalTime.of(6, 0),
            endTime = LocalTime.of(23, 0),
        )
        // Replace schedule with Mon-Fri 06:00-23:00
        masterScheduleCommandService.replaceSchedule(
            setup.masterUser,
            com.qleex.masters.dto.UpsertScheduleDto(
                slots = listOf(QleeDay.MONDAY, QleeDay.TUESDAY, QleeDay.WEDNESDAY, QleeDay.THURSDAY, QleeDay.FRIDAY).map { day ->
                    com.qleex.masters.dto.ScheduleSlotDto(dayOfWeek = day, startTime = LocalTime.of(6, 0), endTime = LocalTime.of(23, 0))
                },
            ),
        )
        qa = QueryCountAssert(entityManagerFactory, entityManager)
    }

    private fun seedBookings(n: Int) {
        val zone = ZoneId.of("Europe/Moscow")
        var date = baseMonday
        var hour = 8
        repeat(n) { i ->
            val startsAt = date.atTime(hour, 0).atZone(zone).toInstant()
            bookingService.createBooking(
                setup.clientUser,
                CreateBookingDto(
                    masterId = setup.masterId,
                    serviceId = setup.serviceId,
                    startsAt = startsAt,
                ),
            )
            hour++
            if (hour >= 22) { hour = 8; date = date.plusDays(1) }
        }
        entityManager.clear()
    }

    @Test
    fun `getMyBookings — 5 bookings — baseline`() {
        seedBookings(5)
        qa.assertQueryBudget("getMyBookings(5)", 25) {
            bookingQueryService.getMyBookings(setup.clientUser)
        }
    }

    @Test
    fun `getMyBookings — 20 bookings — near-flat scaling`() {
        seedBookings(20)
        qa.assertQueryBudget("getMyBookings(20)", 60) {
            bookingQueryService.getMyBookings(setup.clientUser)
        }
    }

    @Test
    fun `getMyBookingsPaged page 0 size 10`() {
        seedBookings(20)
        qa.assertQueryBudget("getMyBookingsPaged(0,10)", 40) {
            bookingQueryService.getMyBookingsPaged(setup.clientUser, 0, 10)
        }
    }

    @Test
    fun `getBooking detail — single booking`() {
        seedBookings(1)
        val bookingId = bookingRepository.findAll().first().id!!
        qa.assertQueryBudget("getBooking(detail)", 15) {
            bookingQueryService.getBooking(setup.clientUser, bookingId)
        }
    }

    @Test
    fun `getAvailableSlots — slot lookup`() {
        val date = LocalDate.now()
            .plusWeeks(2)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
        qa.assertQueryBudget("getAvailableSlots", 20) {
            slotAvailabilityService.getAvailableSlots(setup.masterId, date, listOf(setup.serviceId))
        }
    }
}
