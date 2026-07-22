package com.qleex.bookings

import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.recurring.RecurringBookingService
import com.qleex.bookings.recurring.entity.RecurringBooking
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bookings.recurring.enums.SeriesCancelledBy
import com.qleex.bookings.recurring.repository.RecurringBookingRepository
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.MasterProfileService
import com.qleex.masters.MasterScheduleCommandService
import com.qleex.masters.MasterServiceCrudService
import com.qleex.masters.dto.ScheduleSlotDto
import com.qleex.masters.dto.SetVacationDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.*
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentCreationService
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentQueryService
import com.qleex.payments.PaymentService
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.storage.StorageService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.dao.DataIntegrityViolationException
import java.time.*
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BookingSafetyNetsTest {

    // ── BookingService mocks ─────────────────────────────────────────────────

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var paymentService: PaymentService

    @Mock lateinit var paymentCreationService: PaymentCreationService

    @Mock lateinit var paymentQueryService: PaymentQueryService

    @Mock lateinit var promoCodeService: com.qleex.promo.PromoCodeService

    @Mock lateinit var reviewRepository: ReviewRepository

    @Mock lateinit var auditService: com.qleex.audit.AuditService

    @Mock lateinit var recurringBookingService: RecurringBookingService

    @Mock lateinit var serviceBundleResolver: ServiceBundleResolver

    @Mock lateinit var bookingServiceItemRepository: com.qleex.bookings.repository.BookingServiceItemRepository

    @Mock lateinit var clientNoteRepository: com.qleex.clientnotes.ClientNoteRepository

    @Mock lateinit var clientTagAssignmentRepository: com.qleex.clientnotes.ClientTagAssignmentRepository

    @Mock lateinit var clientCrmAssembler: com.qleex.clientnotes.ClientCrmAssembler

    @Mock lateinit var chatService: com.qleex.chat.ChatService

    @Mock lateinit var waitlistService: com.qleex.waitlist.WaitlistService

    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository

    @Mock lateinit var bookingFundingResolver: BookingFundingResolver

    @Mock lateinit var bookingFundingReversalService: BookingFundingReversalService

    @Mock lateinit var giftCardService: com.qleex.giftcards.GiftCardService

    @Mock lateinit var giftCardUsageRepository: com.qleex.giftcards.repository.GiftCardUsageRepository

    @Mock lateinit var packageService: com.qleex.packages.PackageService

    @Mock lateinit var timeBlockRepository: MasterTimeBlockRepository

    @Mock lateinit var slotAvailabilityService: com.qleex.bookings.SlotAvailabilityService

    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository

    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository

    @Mock lateinit var bookingIntentService: com.qleex.bookings.intent.BookingIntentService

    // ── MasterProfileService mocks ───────────────────────────────────────────

    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository

    @Mock lateinit var serviceVariantRepository: ServiceVariantRepository

    @Mock lateinit var storageService: StorageService

    @Mock lateinit var slugService: com.qleex.masters.SlugService

    @Mock lateinit var slugHistoryRepository: MasterSlugHistoryRepository

    @Mock lateinit var systemCancellationService: SystemBookingCancellationService

    @Mock lateinit var recurringBookingRepository: RecurringBookingRepository

    @Mock lateinit var nextSlotService: com.qleex.bookings.NextSlotService

    @Mock lateinit var masterIntakeFormRepository: com.qleex.intake.repository.IntakeFormRepository

    @Mock lateinit var bookingOutcomeAggregator: com.qleex.analytics.BookingOutcomeAggregator

    private val fixedInstant = Instant.parse("2026-03-23T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
    private val chatPolicy = com.qleex.chat.BookingChatPolicy()

    private lateinit var bookingService: BookingService
    private lateinit var rescheduleCommandService: RescheduleCommandService
    private lateinit var masterProfileService: MasterProfileService
    private lateinit var masterServiceCrudService: MasterServiceCrudService
    private lateinit var masterScheduleCommandService: MasterScheduleCommandService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val bookingId2 = UUID.fromString("00000000-0000-0000-0000-000000000041")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT, telegramClientChatId = 111L)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER, telegramMasterChatId = 222L)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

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

    private fun testBooking(
        id: UUID = bookingId,
        status: BookingStatus = BookingStatus.PENDING,
        master: MasterProfile = testMasterProfile(),
        service: MasterService = testMasterService(master),
    ): Booking {
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2026-03-25T10:00:00Z"),
            endsAt = Instant.parse("2026-03-25T11:00:00Z"),
            status = status,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        setId(booking, id)
        return booking
    }

    @BeforeEach
    fun setUp() {
        val meterRegistry = io.micrometer.core.instrument.simple.SimpleMeterRegistry()

        val bookingReadEnrichmentService = BookingReadEnrichmentService(reviewRepository, clientNoteRepository, clientTagAssignmentRepository, clientCrmAssembler, chatService, chatPolicy, userAuthIdentityRepository, intakeFormRepository, intakeResponseRepository, bookingRepository, fixedClock)

        // ── BookingService setup ─────────────────────────────────────────────
        val pfp = PaymentFlowProperties(enabled = true)
        val pff = com.qleex.payments.PaymentsFeatureFlag(pfp)
        bookingService = BookingService(
            bookingRepository, masterProfileRepository, masterServiceRepository,
            outboxService, paymentCreationService, promoCodeService,
            recurringBookingService, serviceBundleResolver,
            waitlistService, bookingFundingResolver,
            giftCardService, giftCardUsageRepository, packageService,
            paymentFlowProperties = pfp, paymentsFlag = pff, slotAvailabilityService,
            bookingIntentService,
            bookingReadEnrichmentService,
            salonMasterRepository = mock(),
            emailVerificationGuard = mock(),
            meterRegistry,
            fixedClock,
        )
        rescheduleCommandService = RescheduleCommandService(
            bookingRepository, bookingServiceItemRepository, paymentCreationService,
            outboxService, auditService, slotAvailabilityService,
            bookingReadEnrichmentService,
            bookingFundingReversalService,
            pfp, pff, meterRegistry,
            tools.jackson.databind.json.JsonMapper.builder().build(), fixedClock,
        )

        // ── MasterProfileService setup ───────────────────────────────────────
        whenever(slugService.generateSlug(any())).thenReturn("generated-slug")
        whenever(serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(any())).thenReturn(emptyList())
        masterProfileService = MasterProfileService(
            masterProfileRepository,
            masterServiceRepository,
            masterScheduleRepository,
            masterPortfolioPhotoRepository,
            serviceVariantRepository,
            reviewRepository,
            slugService,
            slugHistoryRepository,
            bookingRepository,
            userAuthIdentityRepository,
            mock<com.qleex.users.repository.UserRepository>(),
            masterIntakeFormRepository,
            bookingOutcomeAggregator,
            mock<com.qleex.salons.repository.SalonRepository>(),
            com.qleex.common.config.CommissionProperties(),
            com.qleex.masters.MasterModerationFeatureFlag(com.qleex.masters.MasterModerationProperties(enabled = false)),
            mock<com.qleex.location.AddressGeocodingService>(),
            fixedClock,
        )
        masterServiceCrudService = MasterServiceCrudService(
            masterServiceRepository,
            serviceVariantRepository,
            masterPortfolioPhotoRepository,
            bookingRepository,
            recurringBookingService,
            systemCancellationService,
            masterProfileService,
            fixedClock,
        )
        masterScheduleCommandService = MasterScheduleCommandService(
            masterProfileRepository,
            masterScheduleRepository,
            masterScheduleExceptionRepository,
            bookingRepository,
            recurringBookingService,
            recurringBookingRepository,
            systemCancellationService,
            masterProfileService,
            fixedClock,
        )

        // Default stubs
        whenever(bookingFundingResolver.resolve(any(), anyOrNull(), anyOrNull(), any(), any(), any(), any()))
            .thenReturn(BookingFunding.StandardPayment(200_000))
        whenever(chatService.getUnreadCountForBookings(any(), any())).thenReturn(emptyMap())
        whenever(paymentCreationService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), null))
        whenever(paymentQueryService.findByBookingId(any())).thenReturn(null)
        whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
        whenever(reviewRepository.countByMasterId(any())).thenReturn(0L)
        whenever(reviewRepository.findBookingIdsWithReview(any())).thenReturn(emptySet())
        whenever(paymentQueryService.findBookingIdsWithCapturedTip(any())).thenReturn(emptySet())
        whenever(paymentQueryService.findTipByBookingId(any())).thenReturn(null)
        whenever(bookingRepository.countNoShowsByClientIds(any())).thenReturn(emptyList())
        whenever(bookingRepository.countRecentNoShowsByClientIds(any(), any())).thenReturn(emptyList())
        whenever(bookingRepository.countLateCancellationsByClientIdsSince(any(), any())).thenReturn(emptyList())
        whenever(bookingRepository.countCompletedByClientIdsAndMaster(any(), any())).thenReturn(emptyList())
        whenever(bookingRepository.countNoShowsByClientSince(any(), any())).thenReturn(0L)
        whenever(bookingRepository.countByClientIdAndStatus(any(), any())).thenReturn(0L)
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(any(), any(), any())).thenReturn(0L)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Race condition tests
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun `createBooking — overlap race returns 409 BusinessRuleException`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val startsAt = Instant.parse("2026-03-23T10:00:00Z")
        val bundle = ServiceBundleResolver.ServiceBundle(
            services = listOf(service),
            resolvedItems = listOf(
                ServiceBundleResolver.ResolvedItem(service = service, effectivePriceKopecks = 200000, effectiveDurationMinutes = 60, variant = null)
            ),
            totalPriceKopecks = 200000,
            totalDurationSeconds = 3600L,
        )
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(service)
        whenever(bookingRepository.countLateCancellationsByClientSince(any(), any())).thenReturn(0L)
        whenever(bookingRepository.countNoShowsByClientSince(any(), any())).thenReturn(0L)
        whenever(serviceBundleResolver.resolve(eq(serviceId), anyOrNull(), eq(masterId), anyOrNull(), anyOrNull()))
            .thenReturn(bundle)
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(eq(masterId), any())).thenReturn(
            listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(8, 0), endTime = LocalTime.of(20, 0)))
        )
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), any())).thenReturn(emptyList())
        whenever(bookingRepository.nextBookingNumber()).thenReturn(1L)
        whenever(timeBlockRepository.existsOverlapping(eq(masterId), any(), any())).thenReturn(false)

        // Simulate DB constraint violation on save
        val rootCause = RuntimeException("ERROR: conflicting key value violates exclusion constraint \"no_master_double_booking\"")
        whenever(bookingRepository.saveAndFlush(any<Booking>()))
            .thenThrow(DataIntegrityViolationException("could not execute", rootCause))

        val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = startsAt)
        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, dto)
        }
        assertTrue(ex.message!!.contains("уже занято"))
    }

    @Test
    fun `rescheduleBooking — overlap race returns 409 BusinessRuleException`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = testBooking(bookingId, BookingStatus.CONFIRMED, master, service)
        val newStartsAt = Instant.parse("2026-03-24T10:00:00Z")

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(eq(masterId), any())).thenReturn(
            listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.TUESDAY, startTime = LocalTime.of(8, 0), endTime = LocalTime.of(20, 0)))
        )
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), any())).thenReturn(emptyList())
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(bookingRepository.nextBookingNumber()).thenReturn(2L)
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(emptyList())
        whenever(timeBlockRepository.existsOverlapping(eq(masterId), any(), any())).thenReturn(false)
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(com.qleex.payments.PaymentAction.NoAction)

        val rootCause = RuntimeException("ERROR: conflicting key value violates exclusion constraint \"no_master_double_booking\"")
        whenever(bookingRepository.saveAndFlush(any<Booking>()))
            .thenThrow(DataIntegrityViolationException("could not execute", rootCause))

        val dto = RescheduleBookingDto(startsAt = newStartsAt)
        val ex = assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)
        }
        assertTrue(ex.message!!.contains("уже занято"))
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Service deletion tests
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun `deleteService — no bookings — OK`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(service)
        whenever(bookingRepository.findFutureByServiceId(eq(serviceId), any(), any())).thenReturn(emptyList())
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        assertDoesNotThrow {
            masterServiceCrudService.deleteService(masterUser, serviceId)
        }
        verify(systemCancellationService, never()).cancelBookings(any(), any())
    }

    @Test
    fun `deleteService — has bookings no force — throws 409`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = testBooking(bookingId, BookingStatus.PENDING, master, service)
        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(service)
        whenever(bookingRepository.findFutureByServiceId(eq(serviceId), any(), any())).thenReturn(listOf(booking))

        val ex = assertThrows(BusinessRuleException::class.java) {
            masterServiceCrudService.deleteService(masterUser, serviceId, force = false)
        }
        assertTrue(ex.message!!.contains("предстоящих записей"))
    }

    @Test
    fun `deleteService — force — cancels bookings and deactivates service`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = testBooking(bookingId, BookingStatus.CONFIRMED, master, service)
        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(service)
        whenever(bookingRepository.findFutureByServiceId(eq(serviceId), any(), any())).thenReturn(listOf(booking))
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        masterServiceCrudService.deleteService(masterUser, serviceId, force = true)

        verify(systemCancellationService).cancelBookings(eq(listOf(booking)), eq(SystemCancelReasons.SERVICE_DELETED))
        assertFalse(service.isActive)
    }

    @Test
    fun `deleteService — force — also cancels recurring series`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(service)
        whenever(bookingRepository.findFutureByServiceId(eq(serviceId), any(), any())).thenReturn(emptyList())
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        masterServiceCrudService.deleteService(masterUser, serviceId, force = true)

        verify(recurringBookingService).cancelSeriesForService(service.id!!)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Vacation auto-cancel tests
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun `setVacation — cancels PENDING bookings in range`() {
        val master = testMasterProfile()
        val pendingBooking = testBooking(bookingId, BookingStatus.PENDING, master)
        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(bookingRepository.findPersonalFutureInRange(eq(masterId), any(), any(), any(), any()))
            .thenReturn(listOf(pendingBooking))
        whenever(systemCancellationService.cancelBookings(any(), any())).thenReturn(listOf(bookingId))

        stubBuildProfileDto(master)

        val result = masterScheduleCommandService.setVacation(
            masterUser, SetVacationDto(LocalDate.of(2026, 3, 25), LocalDate.of(2026, 3, 30))
        )

        verify(systemCancellationService).cancelBookings(eq(listOf(pendingBooking)), eq(SystemCancelReasons.VACATION))
        assertEquals(1, result.affectedBookingsCount)
    }

    @Test
    fun `setVacation — cancels CONFIRMED bookings in range`() {
        val master = testMasterProfile()
        val confirmedBooking = testBooking(bookingId, BookingStatus.CONFIRMED, master)
        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(bookingRepository.findPersonalFutureInRange(eq(masterId), any(), any(), any(), any()))
            .thenReturn(listOf(confirmedBooking))
        whenever(systemCancellationService.cancelBookings(any(), any())).thenReturn(listOf(bookingId))

        stubBuildProfileDto(master)

        val result = masterScheduleCommandService.setVacation(
            masterUser, SetVacationDto(LocalDate.of(2026, 3, 25), LocalDate.of(2026, 3, 30))
        )

        verify(systemCancellationService).cancelBookings(eq(listOf(confirmedBooking)), eq(SystemCancelReasons.VACATION))
    }

    @Test
    fun `setVacation — skips past and already-cancelled`() {
        val master = testMasterProfile()
        // findPersonalFutureInRange already filters by status — returns only PENDING/CONFIRMED
        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(bookingRepository.findPersonalFutureInRange(eq(masterId), any(), any(), any(), any()))
            .thenReturn(emptyList())
        whenever(systemCancellationService.cancelBookings(any(), any())).thenReturn(emptyList())

        stubBuildProfileDto(master)

        val result = masterScheduleCommandService.setVacation(
            masterUser, SetVacationDto(LocalDate.of(2026, 3, 25), LocalDate.of(2026, 3, 30))
        )

        assertEquals(0, result.affectedBookingsCount)
        assertEquals(emptyList<UUID>(), result.cancelledBookingIds)
    }

    @Test
    fun `setVacation — returns cancelled IDs`() {
        val master = testMasterProfile()
        val b1 = testBooking(bookingId, BookingStatus.PENDING, master)
        val b2 = testBooking(bookingId2, BookingStatus.CONFIRMED, master)
        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(bookingRepository.findPersonalFutureInRange(eq(masterId), any(), any(), any(), any()))
            .thenReturn(listOf(b1, b2))
        whenever(systemCancellationService.cancelBookings(any(), any()))
            .thenReturn(listOf(bookingId, bookingId2))

        stubBuildProfileDto(master)

        val result = masterScheduleCommandService.setVacation(
            masterUser, SetVacationDto(LocalDate.of(2026, 3, 25), LocalDate.of(2026, 3, 30))
        )

        assertEquals(2, result.affectedBookingsCount)
        assertEquals(listOf(bookingId, bookingId2), result.cancelledBookingIds)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // Recurring sync on schedule change tests
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun `replaceSchedule — cancels series on conflicting day`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        // Series on MONDAY, but new schedule has no MONDAY
        val series = RecurringBooking(
            client = clientUser, master = master, service = service,
            intervalWeeks = 1, dayOfWeek = DayOfWeek.MONDAY,
            preferredTime = LocalTime.of(10, 0), masterTimezone = "UTC",
            nextOccurrenceDate = LocalDate.of(2026, 3, 30),
        )
        setId(series, UUID.fromString("00000000-0000-0000-0000-000000000090"))

        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterScheduleRepository.save(any<MasterSchedule>())).thenAnswer { inv ->
            val sch = inv.arguments[0] as MasterSchedule
            if (sch.id == null) setId(sch, UUID.randomUUID())
            sch
        }
        whenever(recurringBookingRepository.findActiveByMasterId(masterId)).thenReturn(listOf(series))

        // New schedule: only TUESDAY
        val dto = UpsertScheduleDto(
            slots = listOf(ScheduleSlotDto(dayOfWeek = DayOfWeek.TUESDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0)))
        )
        masterScheduleCommandService.replaceSchedule(masterUser, dto)

        verify(recurringBookingService).cancelSeries(
            eq(series),
            eq(SeriesCancelledBy.SYSTEM),
            eq(SeriesCancellationReason.SCHEDULE_CHANGED),
        )
    }

    @Test
    fun `replaceSchedule — cancels series on conflicting time`() {
        val master = testMasterProfile()
        val service = testMasterService(master) // 60min duration
        // Series at 10:00 MONDAY (ends 11:00), new schedule MONDAY 14:00-18:00
        val series = RecurringBooking(
            client = clientUser, master = master, service = service,
            intervalWeeks = 1, dayOfWeek = DayOfWeek.MONDAY,
            preferredTime = LocalTime.of(10, 0), masterTimezone = "UTC",
            nextOccurrenceDate = LocalDate.of(2026, 3, 30),
        )
        setId(series, UUID.fromString("00000000-0000-0000-0000-000000000091"))

        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterScheduleRepository.save(any<MasterSchedule>())).thenAnswer { inv ->
            val sch = inv.arguments[0] as MasterSchedule
            if (sch.id == null) setId(sch, UUID.randomUUID())
            sch
        }
        whenever(recurringBookingRepository.findActiveByMasterId(masterId)).thenReturn(listOf(series))

        val dto = UpsertScheduleDto(
            slots = listOf(ScheduleSlotDto(dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(14, 0), endTime = LocalTime.of(18, 0)))
        )
        masterScheduleCommandService.replaceSchedule(masterUser, dto)

        verify(recurringBookingService).cancelSeries(
            eq(series),
            eq(SeriesCancelledBy.SYSTEM),
            eq(SeriesCancellationReason.SCHEDULE_CHANGED),
        )
    }

    @Test
    fun `replaceSchedule — keeps valid series`() {
        val master = testMasterProfile()
        val service = testMasterService(master) // 60min
        // Series at 10:00 MONDAY (ends 11:00), new schedule MONDAY 9:00-18:00 → fits
        val series = RecurringBooking(
            client = clientUser, master = master, service = service,
            intervalWeeks = 1, dayOfWeek = DayOfWeek.MONDAY,
            preferredTime = LocalTime.of(10, 0), masterTimezone = "UTC",
            nextOccurrenceDate = LocalDate.of(2026, 3, 30),
        )
        setId(series, UUID.fromString("00000000-0000-0000-0000-000000000092"))

        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterScheduleRepository.save(any<MasterSchedule>())).thenAnswer { inv ->
            val sch = inv.arguments[0] as MasterSchedule
            if (sch.id == null) setId(sch, UUID.randomUUID())
            sch
        }
        whenever(recurringBookingRepository.findActiveByMasterId(masterId)).thenReturn(listOf(series))

        val dto = UpsertScheduleDto(
            slots = listOf(ScheduleSlotDto(dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0)))
        )
        masterScheduleCommandService.replaceSchedule(masterUser, dto)

        verify(recurringBookingService, never()).cancelSeries(any(), any(), any())
    }

    @Test
    fun `replaceSchedule — uses SCHEDULE_CHANGED reason`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val series = RecurringBooking(
            client = clientUser, master = master, service = service,
            intervalWeeks = 2, dayOfWeek = DayOfWeek.FRIDAY,
            preferredTime = LocalTime.of(15, 0), masterTimezone = "UTC",
            nextOccurrenceDate = LocalDate.of(2026, 4, 3),
        )
        setId(series, UUID.fromString("00000000-0000-0000-0000-000000000093"))

        whenever(masterProfileRepository.findByUserId(masterUser.id!!)).thenReturn(master)
        whenever(masterScheduleRepository.save(any<MasterSchedule>())).thenAnswer { inv ->
            val sch = inv.arguments[0] as MasterSchedule
            if (sch.id == null) setId(sch, UUID.randomUUID())
            sch
        }
        whenever(recurringBookingRepository.findActiveByMasterId(masterId)).thenReturn(listOf(series))

        // Empty schedule — all series cancelled
        val dto = UpsertScheduleDto(
            slots = listOf(ScheduleSlotDto(dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0)))
        )
        masterScheduleCommandService.replaceSchedule(masterUser, dto)

        val captor = argumentCaptor<SeriesCancellationReason>()
        verify(recurringBookingService).cancelSeries(eq(series), eq(SeriesCancelledBy.SYSTEM), captor.capture())
        assertEquals(SeriesCancellationReason.SCHEDULE_CHANGED, captor.firstValue)
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun stubBuildProfileDto(master: MasterProfile) {
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0)
        whenever(bookingRepository.countByMasterIdAndStatus(eq(masterId), any())).thenReturn(0L)
        whenever(userAuthIdentityRepository.existsByUserIdAndProviderAndAccountContext(eq(masterUser.id!!), any(), any())).thenReturn(false)
    }
}
