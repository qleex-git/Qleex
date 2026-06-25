package com.qleex.salons

import com.qleex.bookings.BookingReadEnrichmentService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.payments.PaymentQueryService
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Focuses on [SalonCalendarQueryService.validateRange] — the cheap guard branch that runs before any
 * repository access. An inverted, zero-width, or too-wide (> 90 day) range must throw [BusinessRuleException]
 * and never touch the data layer.
 */
@ExtendWith(MockitoExtension::class)
class SalonCalendarQueryServiceTest {

    @Mock lateinit var salonRepository: SalonRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var scheduleRepository: SalonMasterScheduleRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var bookingServiceItemRepository: BookingServiceItemRepository

    @Mock lateinit var bookingReadEnrichmentService: BookingReadEnrichmentService

    @Mock lateinit var paymentQueryService: PaymentQueryService

    @Mock lateinit var reviewRepository: ReviewRepository

    private lateinit var service: SalonCalendarQueryService

    private val owner = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.MASTER)

    @org.junit.jupiter.api.BeforeEach
    fun setUp() {
        service = SalonCalendarQueryService(
            salonRepository, salonMasterRepository, scheduleRepository, masterProfileRepository,
            bookingRepository, bookingServiceItemRepository, bookingReadEnrichmentService,
            paymentQueryService, reviewRepository,
        )
    }

    @Test
    fun `rejects an inverted range (from after to)`() {
        val from = Instant.parse("2026-06-10T00:00:00Z")
        val to = Instant.parse("2026-06-01T00:00:00Z")

        assertThrows<BusinessRuleException> { service.getSalonCalendar(owner, from, to) }

        verify(masterProfileRepository, never()).findByUserId(any())
        verifyNoInteractions(bookingRepository)
    }

    @Test
    fun `rejects a zero-width range (from equals to)`() {
        val instant = Instant.parse("2026-06-01T00:00:00Z")

        assertThrows<BusinessRuleException> { service.getSalonCalendar(owner, instant, instant) }

        verify(masterProfileRepository, never()).findByUserId(any())
    }

    @Test
    fun `rejects a range wider than the 90-day cap`() {
        val from = Instant.parse("2026-06-01T00:00:00Z")
        val to = from.plus(91, ChronoUnit.DAYS)

        assertThrows<BusinessRuleException> { service.getSalonCalendar(owner, from, to) }

        verify(masterProfileRepository, never()).findByUserId(any())
        verifyNoInteractions(bookingRepository, salonRepository)
    }
}
