package com.qleex.integration

import com.qleex.bookings.BookingQueryService
import com.qleex.bookings.BookingService
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.repository.BookingRepository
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

    @BeforeEach
    fun setUp() {
        setup = setupMasterWithSchedule()
        qa = QueryCountAssert(entityManagerFactory, entityManager)
    }

    private fun futureMonday10am(): Instant {
        val monday = LocalDate.of(2099, 1, 1)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
        return monday.atTime(10, 0).atZone(ZoneId.of("Europe/Moscow")).toInstant()
    }

    private fun seedBookings(n: Int) {
        val baseTime = futureMonday10am()
        repeat(n) { i ->
            val startsAt = baseTime.plus(Duration.ofDays(7L * i))
            bookingService.createBooking(
                setup.clientUser,
                CreateBookingDto(
                    masterId = setup.masterId,
                    serviceId = setup.serviceId,
                    startsAt = startsAt,
                ),
            )
        }
        entityManager.flush()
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
        qa.assertQueryBudget("getMyBookings(20)", 25) {
            bookingQueryService.getMyBookings(setup.clientUser)
        }
    }

    @Test
    fun `getMyBookingsPaged page 0 size 10`() {
        seedBookings(20)
        qa.assertQueryBudget("getMyBookingsPaged(0,10)", 20) {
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
        val date = LocalDate.of(2099, 1, 1)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
        qa.assertQueryBudget("getAvailableSlots", 12) {
            slotAvailabilityService.getAvailableSlots(setup.masterId, date, listOf(setup.serviceId))
        }
    }
}
