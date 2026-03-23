package com.qleex.masters

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.dto.CreateScheduleExceptionDto
import com.qleex.masters.dto.SetVacationDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.masters.repository.*
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.storage.StorageService
import com.qleex.subscriptions.SubscriptionService
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ScheduleExceptionServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var masterServiceRepository: MasterServiceRepository
    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository
    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository
    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository
    @Mock lateinit var reviewRepository: ReviewRepository
    @Mock lateinit var outboxService: OutboxService
    @Mock lateinit var storageService: StorageService
    @Mock lateinit var subscriptionService: SubscriptionService
    @Mock lateinit var slugService: SlugService
    @Mock lateinit var slugHistoryRepository: MasterSlugHistoryRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var recurringBookingService: com.qleex.bookings.recurring.RecurringBookingService
    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @Mock lateinit var nextSlotService: com.qleex.bookings.NextSlotService
    @Mock lateinit var serviceVariantRepository: com.qleex.masters.repository.ServiceVariantRepository
    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository
    @Mock lateinit var systemCancellationService: com.qleex.bookings.SystemBookingCancellationService
    @Mock lateinit var recurringBookingRepository: com.qleex.bookings.recurring.repository.RecurringBookingRepository
    @Mock lateinit var bookingOutcomeAggregator: com.qleex.analytics.BookingOutcomeAggregator

    private lateinit var service: MasterProfileService
    // Fixed at 2026-03-18 12:00 UTC
    private val fixedClock = Clock.fixed(Instant.parse("2026-03-18T12:00:00Z"), ZoneOffset.UTC)

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val exceptionId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val masterUser = testUser(id = userId, role = Role.MASTER)

    private fun testMasterProfile(): MasterProfile {
        val p = MasterProfile(user = masterUser, displayName = "Test", city = "Moscow", timezone = "UTC")
        setId(p, masterId)
        return p
    }

    @BeforeEach
    fun setUp() {
        whenever(subscriptionService.isPremiumMaster(any())).thenReturn(false)
        service = MasterProfileService(
            masterProfileRepository, masterServiceRepository, masterScheduleRepository,
            masterPortfolioPhotoRepository, masterScheduleExceptionRepository,
            serviceVariantRepository,
            reviewRepository, outboxService, storageService, subscriptionService,
            slugService, slugHistoryRepository, bookingRepository, recurringBookingService,
            userAuthIdentityRepository, nextSlotService, intakeFormRepository,
            systemCancellationService, recurringBookingRepository, bookingOutcomeAggregator, fixedClock,
        )
    }

    // ── Exception CRUD ──────────────────────────────────────────────────────

    @Test
    fun `add DAY_OFF creates exception`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterScheduleExceptionRepository.countByMasterId(masterId)).thenReturn(0L)
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(masterScheduleExceptionRepository.save(any<MasterScheduleException>())).thenAnswer {
            val e = it.arguments[0] as MasterScheduleException
            setId(e, exceptionId)
            e
        }

        val dto = CreateScheduleExceptionDto(date = LocalDate.of(2026, 3, 20), type = ScheduleExceptionType.DAY_OFF)
        val result = service.upsertScheduleException(masterUser, dto)

        assertEquals(ScheduleExceptionType.DAY_OFF, result.type)
        assertNull(result.startTime)
        assertNull(result.endTime)
    }

    @Test
    fun `add CUSTOM_HOURS creates exception with times`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterScheduleExceptionRepository.countByMasterId(masterId)).thenReturn(0L)
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(masterScheduleExceptionRepository.save(any<MasterScheduleException>())).thenAnswer {
            val e = it.arguments[0] as MasterScheduleException
            setId(e, exceptionId)
            e
        }

        val dto = CreateScheduleExceptionDto(
            date = LocalDate.of(2026, 3, 20),
            type = ScheduleExceptionType.CUSTOM_HOURS,
            startTime = LocalTime.of(14, 0),
            endTime = LocalTime.of(18, 0),
        )
        val result = service.upsertScheduleException(masterUser, dto)

        assertEquals(ScheduleExceptionType.CUSTOM_HOURS, result.type)
        assertEquals(LocalTime.of(14, 0), result.startTime)
        assertEquals(LocalTime.of(18, 0), result.endTime)
    }

    @Test
    fun `upsert replaces existing exception`() {
        val profile = testMasterProfile()
        val existing = MasterScheduleException(
            master = profile, exceptionDate = LocalDate.of(2026, 3, 20),
            type = ScheduleExceptionType.CUSTOM_HOURS, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(14, 0),
        ).also { setId(it, exceptionId) }

        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterScheduleExceptionRepository.countByMasterId(masterId)).thenReturn(1L)
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(masterId, LocalDate.of(2026, 3, 20))).thenReturn(existing)
        whenever(masterScheduleExceptionRepository.save(any<MasterScheduleException>())).thenAnswer {
            val e = it.arguments[0] as MasterScheduleException
            setId(e, UUID.randomUUID())
            e
        }

        val dto = CreateScheduleExceptionDto(date = LocalDate.of(2026, 3, 20), type = ScheduleExceptionType.DAY_OFF)
        service.upsertScheduleException(masterUser, dto)

        verify(masterScheduleExceptionRepository).delete(existing)
        verify(masterScheduleExceptionRepository).save(argThat { type == ScheduleExceptionType.DAY_OFF })
    }

    @Test
    fun `reject past date`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)

        val dto = CreateScheduleExceptionDto(date = LocalDate.of(2026, 3, 17), type = ScheduleExceptionType.DAY_OFF)
        assertThrows(BusinessRuleException::class.java) { service.upsertScheduleException(masterUser, dto) }
    }

    @Test
    fun `reject CUSTOM_HOURS without times`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterScheduleExceptionRepository.countByMasterId(masterId)).thenReturn(0L)
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)

        val dto = CreateScheduleExceptionDto(date = LocalDate.of(2026, 3, 20), type = ScheduleExceptionType.CUSTOM_HOURS)
        assertThrows(BusinessRuleException::class.java) { service.upsertScheduleException(masterUser, dto) }
    }

    @Test
    fun `delete wrong master returns 404`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterScheduleExceptionRepository.deleteByMasterIdAndId(masterId, exceptionId)).thenReturn(0L)

        assertThrows(NotFoundException::class.java) { service.deleteScheduleException(masterUser, exceptionId) }
    }

    // ── Vacation ────────────────────────────────────────────────────────────

    @Test
    fun `set vacation returns affected count`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        // 3 affected bookings found
        val b1: com.qleex.bookings.entity.Booking = mock()
        val b2: com.qleex.bookings.entity.Booking = mock()
        val b3: com.qleex.bookings.entity.Booking = mock()
        whenever(bookingRepository.findFutureInRange(eq(masterId), any(), any(), any()))
            .thenReturn(listOf(b1, b2, b3))
        whenever(systemCancellationService.cancelBookings(any(), any()))
            .thenReturn(listOf(
                java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), java.util.UUID.randomUUID()
            ))
        // DTO build stubs
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0L)
        whenever(bookingRepository.countByMasterIdAndStatus(eq(masterId), any())).thenReturn(0L)
        whenever(userAuthIdentityRepository.existsByUserIdAndProviderAndAccountContext(eq(userId), any(), any())).thenReturn(false)

        val dto = SetVacationDto(vacationStart = LocalDate.of(2026, 4, 1), vacationEnd = LocalDate.of(2026, 4, 10))
        val result = service.setVacation(masterUser, dto)

        assertEquals(3, result.affectedBookingsCount)
        assertEquals(LocalDate.of(2026, 4, 1), result.profile.vacationStart)
    }

    @Test
    fun `reject vacation end before start`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)

        val dto = SetVacationDto(vacationStart = LocalDate.of(2026, 4, 10), vacationEnd = LocalDate.of(2026, 4, 1))
        assertThrows(BusinessRuleException::class.java) { service.setVacation(masterUser, dto) }
    }

    @Test
    fun `clear vacation sets null`() {
        val profile = testMasterProfile().apply {
            vacationStart = LocalDate.of(2026, 4, 1)
            vacationEnd = LocalDate.of(2026, 4, 10)
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0L)

        val result = service.setVacation(masterUser, SetVacationDto())

        assertEquals(0, result.affectedBookingsCount)
        assertNull(profile.vacationStart)
        assertNull(profile.vacationEnd)
    }

    @Test
    fun `same-day exception within vacation allowed but ignored by resolver`() {
        // This tests that creating an exception during a vacation period is permitted at service level.
        // The resolver will still return VACATION (tested in DayAvailabilityResolverTest).
        val profile = testMasterProfile().apply {
            vacationStart = LocalDate.of(2026, 3, 15)
            vacationEnd = LocalDate.of(2026, 3, 25)
        }
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterScheduleExceptionRepository.countByMasterId(masterId)).thenReturn(0L)
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(masterScheduleExceptionRepository.save(any<MasterScheduleException>())).thenAnswer {
            val e = it.arguments[0] as MasterScheduleException
            setId(e, exceptionId)
            e
        }

        // Should not throw — exception creation within vacation is allowed
        val dto = CreateScheduleExceptionDto(date = LocalDate.of(2026, 3, 20), type = ScheduleExceptionType.DAY_OFF)
        val result = service.upsertScheduleException(masterUser, dto)
        assertEquals(ScheduleExceptionType.DAY_OFF, result.type)
    }
}
