package com.qleex.integration

import com.qleex.bookings.BookingLifecycleCommandService
import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

class DoubleBookingIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var bookingService: BookingService

    @Autowired
    lateinit var bookingLifecycleCommandService: BookingLifecycleCommandService

    @Autowired
    lateinit var bookingRepository: BookingRepository

    private lateinit var setup: MasterSetup
    private val monday: LocalDate = LocalDate.now()
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY))

    @BeforeEach
    fun setUp() {
        setup = setupMasterWithSchedule()
    }

    @Test
    fun `app-level overlap check rejects second booking for same slot`() {
        val startsAt = monday.atTime(10, 0)
            .atZone(ZoneId.of("Europe/Moscow"))
            .toInstant()

        val firstBooking = bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = startsAt,
            ),
        )
        assertNotNull(firstBooking.id)

        val exception = assertThrows<BusinessRuleException> {
            bookingService.createBooking(
                setup.clientUser,
                CreateBookingDto(
                    masterId = setup.masterId,
                    serviceId = setup.serviceId,
                    startsAt = startsAt,
                ),
            )
        }
        assertEquals("The selected time slot is already taken", exception.message)
    }

    @Test
    fun `CANCELLED booking frees the slot for rebooking`() {
        val startsAt = monday.atTime(10, 0)
            .atZone(ZoneId.of("Europe/Moscow"))
            .toInstant()

        val firstBooking = bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = startsAt,
            ),
        )

        bookingLifecycleCommandService.cancelBooking(
            setup.clientUser,
            firstBooking.id,
            CancelBookingDto(reason = "Changed my mind"),
        )

        val secondBooking = bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(
                masterId = setup.masterId,
                serviceId = setup.serviceId,
                startsAt = startsAt,
            ),
        )

        assertNotNull(secondBooking.id)
        assertEquals(BookingStatus.PENDING, secondBooking.status)
    }

    @Test
    fun `GIST constraint rejects overlapping direct repository insert`() {
        val masterProfile = masterProfileRepository.findByUserId(setup.masterUser.id!!)!!
        val service = masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterProfile.id!!).first()

        val startsAt = monday.atTime(14, 0)
            .atZone(ZoneId.of("Europe/Moscow"))
            .toInstant()
        val endsAt = startsAt.plusSeconds(3600)

        val firstBooking = Booking(
            client = setup.clientUser,
            master = masterProfile,
            service = service,
            startsAt = startsAt,
            endsAt = endsAt,
            status = BookingStatus.PENDING,
        )
        bookingRepository.saveAndFlush(firstBooking)

        val overlappingBooking = Booking(
            client = setup.clientUser,
            master = masterProfile,
            service = service,
            startsAt = startsAt,
            endsAt = endsAt,
            status = BookingStatus.PENDING,
        )

        assertThrows<DataIntegrityViolationException> {
            bookingRepository.saveAndFlush(overlappingBooking)
        }
    }
}
