package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.dto.ReschedulePaymentAction
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.enums.RescheduleBlockedReason
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.ClientCountProjection
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.response.ErrorCode
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentCreationService
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentQueryService
import com.qleex.payments.PaymentService
import com.qleex.payments.dto.CreateTipDto
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import com.qleex.promo.PromoCodeService
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.waitlist.WaitlistService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.security.access.AccessDeniedException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.*

@ExtendWith(MockitoExtension::class)
class BookingServiceTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var paymentService: PaymentService

    @Mock lateinit var paymentCreationService: PaymentCreationService

    @Mock lateinit var paymentQueryService: PaymentQueryService

    @Mock lateinit var promoCodeService: PromoCodeService

    @Mock lateinit var reviewRepository: ReviewRepository

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var recurringBookingService: com.qleex.bookings.recurring.RecurringBookingService

    @Mock lateinit var serviceBundleResolver: ServiceBundleResolver

    @Mock lateinit var bookingServiceItemRepository: com.qleex.bookings.repository.BookingServiceItemRepository

    @Mock lateinit var clientNoteRepository: com.qleex.clientnotes.ClientNoteRepository

    @Mock lateinit var clientTagAssignmentRepository: com.qleex.clientnotes.ClientTagAssignmentRepository

    @Mock lateinit var clientCrmAssembler: com.qleex.clientnotes.ClientCrmAssembler

    @Mock lateinit var chatService: com.qleex.chat.ChatService
    private val chatPolicy = com.qleex.chat.BookingChatPolicy()

    @Mock lateinit var waitlistService: WaitlistService

    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository

    @Mock lateinit var bookingFundingResolver: BookingFundingResolver

    @Mock lateinit var bookingFundingReversalService: BookingFundingReversalService

    @Mock lateinit var giftCardService: com.qleex.giftcards.GiftCardService

    @Mock lateinit var giftCardUsageRepository: com.qleex.giftcards.repository.GiftCardUsageRepository

    @Mock lateinit var packageService: com.qleex.packages.PackageService

    @Mock lateinit var slotAvailabilityService: SlotAvailabilityService

    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository

    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository

    @Mock lateinit var bookingIntentService: com.qleex.bookings.intent.BookingIntentService
    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var bookingReadEnrichmentService: BookingReadEnrichmentService
    private lateinit var bookingService: BookingService
    private lateinit var emailVerificationGuard: com.qleex.notifications.email.EmailVerificationGuard
    private lateinit var rescheduleCommandService: RescheduleCommandService
    private lateinit var bookingLifecycleCommandService: BookingLifecycleCommandService
    private lateinit var bookingQueryService: BookingQueryService
    private lateinit var tipCommandService: TipCommandService

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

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
        status: BookingStatus = BookingStatus.PENDING,
        master: MasterProfile = testMasterProfile(),
        service: MasterService = testMasterService(master),
    ): Booking {
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        setId(booking, bookingId)
        return booking
    }

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        bookingReadEnrichmentService = BookingReadEnrichmentService(
            reviewRepository, clientNoteRepository, clientTagAssignmentRepository,
            clientCrmAssembler, chatService, chatPolicy, userAuthIdentityRepository,
            intakeFormRepository, intakeResponseRepository, bookingRepository, fixedClock,
        )
        val pfp = PaymentFlowProperties(enabled = true)
        val pff = com.qleex.payments.PaymentsFeatureFlag(pfp)
        emailVerificationGuard = mock()
        bookingService = BookingService(
            bookingRepository, masterProfileRepository, masterServiceRepository,
            outboxService, paymentCreationService, promoCodeService,
            recurringBookingService, serviceBundleResolver,
            waitlistService, bookingFundingResolver,
            giftCardService, giftCardUsageRepository, packageService,
            paymentFlowProperties = pfp, paymentsFlag = pff, slotAvailabilityService, bookingIntentService,
            bookingReadEnrichmentService, salonMasterRepository = mock(),
            // Default-stubbed guard: requireForBooking returns Unit (Mockito default),
            // matching the PR-6 ship state where app.email.required-for-booking is OFF.
            // The dedicated `emailVerificationGuard rejection propagates from createBooking`
            // test below stubs the guard to throw and asserts BookingService surfaces it.
            emailVerificationGuard,
            meterRegistry, fixedClock,
        )
        rescheduleCommandService = RescheduleCommandService(
            bookingRepository, bookingServiceItemRepository, paymentCreationService,
            outboxService, auditService, slotAvailabilityService,
            bookingReadEnrichmentService,
            bookingFundingReversalService,
            pfp, pff, meterRegistry,
            tools.jackson.databind.json.JsonMapper.builder().build(), fixedClock,
        )
        bookingLifecycleCommandService = BookingLifecycleCommandService(
            bookingRepository, paymentService, paymentQueryService, outboxService, auditService,
            promoCodeService, bookingFundingReversalService,
            bookingReadEnrichmentService, com.qleex.bookings.policy.BookingLifecyclePolicy(),
            meterRegistry, fixedClock, tools.jackson.databind.json.JsonMapper.builder().build(),
        )
        bookingQueryService = BookingQueryService(
            bookingRepository, masterProfileRepository, paymentQueryService,
            bookingServiceItemRepository, bookingReadEnrichmentService,
            reviewRepository, userAuthIdentityRepository, fixedClock,
        )
        tipCommandService = TipCommandService(
            bookingRepository, paymentCreationService, pff, auditService,
            tools.jackson.databind.json.JsonMapper.builder().build(), fixedClock,
        )
        // Default stubs — lenient because not every test reaches these calls
        lenient().whenever(bookingFundingResolver.resolve(any(), anyOrNull(), anyOrNull(), any(), any(), any(), any()))
            .thenReturn(BookingFunding.StandardPayment(200_000))
        lenient().whenever(chatService.getUnreadCountForBookings(any(), any())).thenReturn(emptyMap())
        lenient().whenever(paymentCreationService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), null))
        lenient().whenever(paymentQueryService.findByBookingId(any())).thenReturn(null)
        lenient().whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
        lenient().whenever(reviewRepository.countByMasterId(any())).thenReturn(0L)
        lenient().whenever(reviewRepository.findBookingIdsWithReview(any())).thenReturn(emptySet())
        lenient().whenever(paymentQueryService.findBookingIdsWithCapturedTip(any())).thenReturn(emptySet())
        lenient().whenever(paymentQueryService.findTipByBookingId(any())).thenReturn(null)
        // Client reputation stubs
        lenient().whenever(bookingRepository.countNoShowsByClientIds(any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countRecentNoShowsByClientIds(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countLateCancellationsByClientIdsSince(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countCompletedByClientIdsAndMaster(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countNoShowsByClientSince(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countByClientIdAndStatus(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(any(), any(), any())).thenReturn(0L)
        // Default service bundle resolver stub — returns single-service bundle for default test service
        lenient().whenever(serviceBundleResolver.resolve(any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenAnswer {
            val ms = testMasterService(testMasterProfile())
            val item = ServiceBundleResolver.ResolvedItem(ms, ms.priceKopecks, ms.durationMinutes, null)
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks, listOf(item))
        }
        lenient().whenever(serviceBundleResolver.resolveForSlots(any(), any(), anyOrNull())).thenAnswer {
            val ms = testMasterService(testMasterProfile())
            val item = ServiceBundleResolver.ResolvedItem(ms, ms.priceKopecks, ms.durationMinutes, null)
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks, listOf(item))
        }
        lenient().whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(any())).thenReturn(emptyList())
        lenient().whenever(bookingServiceItemRepository.findAllByBookingIdInOrderBySortOrder(any())).thenReturn(emptyList())
        // Client CRM stubs
        lenient().whenever(clientNoteRepository.findByMasterIdAndClientId(any(), any())).thenReturn(null)
        lenient().whenever(clientNoteRepository.findAllByMasterIdAndClientIdIn(any(), any())).thenReturn(emptyList())
        lenient().whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(any(), any())).thenReturn(emptyList())
        lenient().whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientIdIn(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.findLastMasterNoteByClientIdsAndMaster(any(), any())).thenReturn(emptyList())
        lenient().whenever(clientCrmAssembler.assembleSlim(any(), any(), anyOrNull(), any())).thenReturn(
            com.qleex.clientnotes.ClientCrmSlim(
                segment = com.qleex.clientnotes.enums.ClientSegment.NEW,
                alert = null, tags = emptyList(), internalRating = null, lastVisitNotes = null, totalVisits = 0,
            )
        )
        lenient().whenever(clientCrmAssembler.computeSegment(any(), anyOrNull(), any())).thenReturn(com.qleex.clientnotes.enums.ClientSegment.NEW)
        lenient().whenever(bookingRepository.nextBookingNumber()).thenReturn(1L)
        // saveAndFlush default — used in createBooking/reschedule race-condition handling
        lenient().whenever(bookingRepository.saveAndFlush(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, bookingId)
            b
        }
    }

    // --- createBooking ---

    @Test
    fun `createBooking creates booking and notifies master`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        // Sunday June 1 2025 is a Sunday
        val startsAt = Instant.parse("2025-06-02T10:00:00Z") // Monday
        val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = startsAt)

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            setId(b, bookingId)
            b
        }

        val result = bookingService.createBooking(clientUser, dto)

        assertEquals(bookingId, result.id)
        assertEquals(BookingStatus.PENDING, result.status)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingCreated })
        assertEquals(1.0, meterRegistry.counter("bookings.created").count())
    }

    @Test
    fun `createBooking rejects a BLOCKED or REJECTED master as not found`() {
        for (status in listOf(
            com.qleex.masters.enums.MasterModerationStatus.BLOCKED,
            com.qleex.masters.enums.MasterModerationStatus.REJECTED,
        )) {
            val master = testMasterProfile().apply { moderationStatus = status }
            val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = Instant.parse("2025-06-02T10:00:00Z"))
            whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

            assertThrows(NotFoundException::class.java) {
                bookingService.createBooking(clientUser, dto)
            }
        }
    }

    @Test
    fun `createBooking rejects a non-ACTIVE client (incl PENDING_DELETION grace window)`() {
        // JwtAuthFilter already blocks SUSPENDED / BANNED / DELETED at the edge; the write-path
        // gate ALSO covers PENDING_DELETION (retains read access during the 30-day grace but must
        // take on no new commitments). The gate short-circuits before any master/slot lookup.
        val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = Instant.parse("2025-06-02T10:00:00Z"))
        for (status in listOf(
            com.qleex.users.enums.UserStatus.PENDING_DELETION,
            com.qleex.users.enums.UserStatus.SUSPENDED,
            com.qleex.users.enums.UserStatus.BANNED,
        )) {
            val client = testUser(id = clientId, role = Role.CLIENT, status = status)
            assertThrows(BusinessRuleException::class.java) {
                bookingService.createBooking(client, dto)
            }
        }
    }

    @Test
    fun `createBooking records channel source (explicit, gift-card-derived, default)`() {
        val master = testMasterProfile()
        testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] as Booking }

        fun capturedSourceFor(dto: CreateBookingDto): com.qleex.bookings.enums.BookingSource {
            val captor = argumentCaptor<Booking>()
            bookingService.createBooking(clientUser, dto)
            verify(bookingRepository, atLeastOnce()).saveAndFlush(captor.capture())
            return captor.lastValue.source
        }

        assertEquals(
            com.qleex.bookings.enums.BookingSource.SEARCH,
            capturedSourceFor(CreateBookingDto(masterId, serviceId, startsAt, source = com.qleex.bookings.enums.BookingSource.SEARCH)),
        )
        assertEquals(
            com.qleex.bookings.enums.BookingSource.DIRECT,
            capturedSourceFor(CreateBookingDto(masterId, serviceId, startsAt)),
        )
        // A client cannot self-attribute a server-only source (REBOOK/RECURRING/SALON) — it is
        // ignored and falls back to DIRECT, so the attribution breakdown stays trustworthy.
        assertEquals(
            com.qleex.bookings.enums.BookingSource.DIRECT,
            capturedSourceFor(CreateBookingDto(masterId, serviceId, startsAt, source = com.qleex.bookings.enums.BookingSource.REBOOK)),
        )
    }

    @Test
    fun `emailVerificationGuard rejection propagates from createBooking — repo never touched`() {
        // PR-6 wire-up assertion. With app.email.required-for-booking ON in production
        // (PR-9 rollout), the guard throws EMAIL_REQUIRED_FOR_BOOKING for in-cohort
        // users without a verified email. BookingService must surface that throw, NOT
        // swallow it and proceed to fetch the master / save the booking. Without this
        // test, a future maintainer could delete the guard call at BookingService line
        // ~106 and every other test still passes.
        val cta = mapOf("action" to "ADD_EMAIL", "reason" to "MISSING")
        whenever(emailVerificationGuard.requireForBooking(eq(clientUser))).thenThrow(
            com.qleex.common.exception.BusinessRuleException(
                "Для подтверждения брони и чека добавьте email",
                com.qleex.common.response.ErrorCode.EMAIL_REQUIRED_FOR_BOOKING,
                details = cta,
            ),
        )
        val dto = CreateBookingDto(
            masterId = masterId, serviceId = serviceId,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
        )

        val ex = assertThrows(com.qleex.common.exception.BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, dto)
        }
        assertEquals(com.qleex.common.response.ErrorCode.EMAIL_REQUIRED_FOR_BOOKING, ex.errorCode)
        assertEquals("MISSING", ex.details?.get("reason"))
        // Crucial: the guard fires BEFORE master lookup, late-cancel count, slot check
        // — none of those repositories should be touched.
        verify(masterProfileRepository, never()).findById(any())
        verify(bookingRepository, never()).save(any<Booking>())
    }

    @Test
    fun `createBooking throws when master not found`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, fixedInstant.plusSeconds(3600)))
        }
    }

    @Test
    fun `createBooking throws when master is not active`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        val master = testMasterProfile().apply { isActive = false }
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, fixedInstant.plusSeconds(3600)))
        }
    }

    @Test
    fun `createBooking throws when service not found`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        val master = testMasterProfile()
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolve(eq(serviceId), anyOrNull(), eq(masterId), anyOrNull(), anyOrNull()))
            .thenThrow(NotFoundException("Service not found for this master"))

        assertThrows(NotFoundException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, fixedInstant.plusSeconds(7260)))
        }
    }

    @Test
    fun `createBooking throws when service is not active`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        val master = testMasterProfile()
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolve(eq(serviceId), anyOrNull(), eq(masterId), anyOrNull(), anyOrNull()))
            .thenThrow(BusinessRuleException("Service is not active"))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, fixedInstant.plusSeconds(7260)))
        }
    }

    @Test
    fun `createBooking throws when outside working hours`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T06:00:00Z") // Monday 6am, before 9am schedule
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(slotAvailabilityService.assertBookable(any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenThrow(BusinessRuleException("Selected time is outside the master's working hours"))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
    }

    @Test
    fun `createBooking throws when SlotAvailabilityService detects overlap`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z") // Monday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(slotAvailabilityService.assertBookable(any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenThrow(BusinessRuleException("The selected time slot is already taken"))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
    }

    // --- confirmBooking ---

    @Test
    fun `confirmBooking changes status to CONFIRMED`() {
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingLifecycleCommandService.confirmBooking(masterUser, bookingId)

        assertEquals(BookingStatus.CONFIRMED, result.status)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingConfirmed })
    }

    @Test
    fun `confirmBooking on already CONFIRMED is idempotent no-op`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        // AlreadyInState → returns current DTO, no side effects
        val result = bookingLifecycleCommandService.confirmBooking(masterUser, bookingId)
        assertNotNull(result)
    }

    @Test
    fun `confirmBooking throws when master is not the owner`() {
        val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.MASTER)
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(NotFoundException::class.java) { bookingLifecycleCommandService.confirmBooking(otherUser, bookingId) }
    }

    // --- cancelBooking ---

    @Test
    fun `cancelBooking by client sets CANCELLED and CLIENT`() {
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto("Changed plans"))

        assertEquals(BookingStatus.CANCELLED, result.status)
        assertEquals(CancelledBy.CLIENT, result.cancelledBy)
        assertEquals("Changed plans", result.cancelReason)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingCancelled })
        assertEquals(1.0, meterRegistry.counter("bookings.cancelled").count())
    }

    @Test
    fun `cancelBooking by master sets CANCELLED and MASTER`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingLifecycleCommandService.cancelBooking(masterUser, bookingId, CancelBookingDto("Sick day"))

        assertEquals(BookingStatus.CANCELLED, result.status)
        assertEquals(CancelledBy.MASTER, result.cancelledBy)
    }

    @Test
    fun `cancelBooking throws when booking already completed`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto())
        }
    }

    @Test
    fun `cancelBooking throws AccessDeniedException when user is not related`() {
        val strangerUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(AccessDeniedException::class.java) {
            bookingLifecycleCommandService.cancelBooking(strangerUser, bookingId, CancelBookingDto())
        }
    }

    // --- completeBooking ---

    @Test
    fun `completeBooking changes status to COMPLETED`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingLifecycleCommandService.completeBooking(masterUser, bookingId)

        assertEquals(BookingStatus.COMPLETED, result.status)
    }

    @Test
    fun `completeBooking publishes BOOKING_COMPLETED event`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        bookingLifecycleCommandService.completeBooking(masterUser, bookingId)

        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingCompleted })
    }

    @Test
    fun `completeBooking throws when not CONFIRMED or CLIENT_ARRIVED`() {
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) { bookingLifecycleCommandService.completeBooking(masterUser, bookingId) }
        verify(outboxService, never()).publish(any())
    }

    // --- markNoShow ---

    @Test
    fun `markNoShow changes status to NO_SHOW`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingLifecycleCommandService.markNoShow(masterUser, bookingId)

        assertEquals(BookingStatus.NO_SHOW, result.status)
    }

    @Test
    fun `markNoShow publishes BOOKING_NO_SHOW event`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        bookingLifecycleCommandService.markNoShow(masterUser, bookingId)

        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingNoShow })
    }

    @Test
    fun `markNoShow throws when not CONFIRMED`() {
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) { bookingLifecycleCommandService.markNoShow(masterUser, bookingId) }
        verify(outboxService, never()).publish(any())
    }

    // --- getMyBookings ---

    @Test
    fun `getMyBookings returns client bookings for CLIENT role`() {
        val booking = testBooking()
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDescIdDesc(eq(clientId), any())).thenReturn(org.springframework.data.domain.PageImpl(listOf(booking)))

        val result = bookingQueryService.getMyBookings(clientUser)

        assertEquals(1, result.size)
        assertEquals(bookingId, result[0].id)
    }

    @Test
    fun `getMyBookings returns master bookings for MASTER role`() {
        val master = testMasterProfile()
        val booking = testBooking(master = master)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(bookingRepository.findAllByMasterIdOrderByStartsAtDescIdDesc(eq(masterId), any())).thenReturn(org.springframework.data.domain.PageImpl(listOf(booking)))

        val result = bookingQueryService.getMyBookings(masterUser)

        assertEquals(1, result.size)
    }

    @Test
    fun `getMyBookings returns empty list when master has no profile`() {
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(null)

        val result = bookingQueryService.getMyBookings(masterUser)

        assertTrue(result.isEmpty())
    }

    // --- getBooking ---

    @Test
    fun `getBooking returns booking for client`() {
        val booking = testBooking()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertEquals(bookingId, result.id)
    }

    @Test
    fun `getBooking returns booking for master`() {
        val booking = testBooking()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingQueryService.getBooking(masterUser, bookingId)

        assertEquals(bookingId, result.id)
    }

    @Test
    fun `getBooking throws for unrelated user`() {
        val stranger = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)
        val booking = testBooking()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(NotFoundException::class.java) { bookingQueryService.getBooking(stranger, bookingId) }
    }

    @Test
    fun `getBooking includes depositConfirmationUrl from PENDING payment record`() {
        val booking = testBooking()
        val payment = mock<Payment>()
        whenever(payment.status).thenReturn(PaymentStatus.PENDING)
        whenever(payment.confirmationUrl).thenReturn("https://securepay.tinkoff.ru/api-pages/v2/payment-confirm/epl?orderId=abc")
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(paymentQueryService.findByBookingId(bookingId)).thenReturn(payment)
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertEquals("https://securepay.tinkoff.ru/api-pages/v2/payment-confirm/epl?orderId=abc", result.depositConfirmationUrl)
    }

    // --- Late cancellation ---

    @Test
    fun `cancelBooking marks late cancellation when within window`() {
        val master = testMasterProfile().apply { cancellationWindowHours = 24 }
        val service = testMasterService(master)
        // Booking starts in 2 hours — within 24h window
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(2 * 3600L),
            endsAt = fixedInstant.plusSeconds(3 * 3600L),
            status = BookingStatus.PENDING,
        ).also { setId(it, bookingId) }

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto("Too late"))

        assertTrue(result.isLateCancellation)
    }

    @Test
    fun `cancelBooking does not mark late when outside window`() {
        val master = testMasterProfile().apply { cancellationWindowHours = 24 }
        val service = testMasterService(master)
        // Booking starts in 48 hours — outside 24h window
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(49 * 3600L),
            status = BookingStatus.PENDING,
        ).also { setId(it, bookingId) }

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto("Early cancel"))

        assertFalse(result.isLateCancellation)
    }

    @Test
    fun `cancelBooking by master is never late`() {
        val master = testMasterProfile().apply { cancellationWindowHours = 24 }
        val service = testMasterService(master)
        // Booking starts in 1 hour — within window, but master cancels
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(3600L),
            endsAt = fixedInstant.plusSeconds(2 * 3600L),
            status = BookingStatus.CONFIRMED,
        ).also { setId(it, bookingId) }

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingLifecycleCommandService.cancelBooking(masterUser, bookingId, CancelBookingDto("Sick"))

        assertFalse(result.isLateCancellation)
    }

    @Test
    fun `cancelBooking with zero window is never late for future booking`() {
        val master = testMasterProfile().apply { cancellationWindowHours = 0 }
        val service = testMasterService(master)
        // Booking starts in 2 hours, window = 0
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(2 * 3600L),
            endsAt = fixedInstant.plusSeconds(3 * 3600L),
            status = BookingStatus.PENDING,
        ).also { setId(it, bookingId) }

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto("Changed plans"))

        assertFalse(result.isLateCancellation)
    }

    // --- Blocking frequent late cancellers ---

    @Test
    fun `createBooking throws when client has too many late cancellations`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(3L)

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, fixedInstant.plusSeconds(3600)))
        }
    }

    @Test
    fun `createBooking succeeds when late cancellations below limit`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(2L)
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            setId(b, bookingId)
            b
        }

        val result = bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))

        assertEquals(bookingId, result.id)
    }

    // --- Blocking frequent no-shows ---

    @Test
    fun `createBooking throws when client has too many no-shows`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(3L)

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, fixedInstant.plusSeconds(3600)))
        }
        assertTrue(ex.message!!.contains("неявок"))
    }

    @Test
    fun `createBooking succeeds when no-shows below limit`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(2L)
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            setId(b, bookingId)
            b
        }

        val result = bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))

        assertEquals(bookingId, result.id)
    }

    // --- Timezone support ---

    @Test
    fun `createBooking delegates slot validation to SlotAvailabilityService`() {
        val master = testMasterProfile(timezone = "Asia/Tokyo")
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T00:00:00Z") // 09:00 Tokyo Monday

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        // slotAvailabilityService.assertBookable is a mock — no-op by default (slot is valid)
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            setId(b, bookingId)
            b
        }

        val result = bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))

        assertEquals(bookingId, result.id)
        verify(slotAvailabilityService).assertBookable(eq(master), eq(startsAt), any(), anyOrNull(), anyOrNull())
    }

    // --- Min lead time (S9) ---

    @Test
    fun `createBooking throws when startsAt is less than minAdvanceMinutes from now`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        val master = testMasterProfile() // minAdvanceMinutes defaults to 120
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId,
                fixedInstant.plus(60, ChronoUnit.MINUTES)))
        }
    }

    @Test
    fun `createBooking succeeds when startsAt is exactly minAdvanceMinutes from now`() {
        val master = testMasterProfile() // minAdvanceMinutes defaults to 120
        val ms = testMasterService(master)
        val startsAt = fixedInstant.plus(120, ChronoUnit.MINUTES) // 10:00 UTC on Sunday June 1

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        // slotAvailabilityService.assertBookable is a mock — no-op by default
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            setId(b, bookingId)
            b
        }

        val result = bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))

        assertEquals(bookingId, result.id)
    }

    @Test
    fun `createBooking rejects future-but-too-soon booking`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        val master = testMasterProfile() // minAdvanceMinutes defaults to 120
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId,
                fixedInstant.plus(119, ChronoUnit.MINUTES)))
        }
    }

    // --- Invalid timezone (S10) ---

    @Test
    fun `createBooking throws when SlotAvailabilityService rejects slot`() {
        val master = testMasterProfile(timezone = "Invalid/Zone")
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(slotAvailabilityService.assertBookable(any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenThrow(BusinessRuleException("Master has invalid timezone configuration"))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
    }

    // --- Enriched DTO / batch / action booleans ---

    @Test
    fun `getMyBookings batch fetches payments`() {
        val booking = testBooking()
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDescIdDesc(eq(clientId), any())).thenReturn(org.springframework.data.domain.PageImpl(listOf(booking)))
        whenever(paymentQueryService.findDepositsByBookingIds(listOf(bookingId))).thenReturn(emptyMap())

        bookingQueryService.getMyBookings(clientUser)

        verify(paymentQueryService).findDepositsByBookingIds(listOf(bookingId))
        verify(paymentQueryService, never()).findByBookingId(any())
    }

    @Test
    fun `getMyBookings returns correct hasReview and canReview flags`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDescIdDesc(eq(clientId), any())).thenReturn(org.springframework.data.domain.PageImpl(listOf(booking)))
        whenever(paymentQueryService.findDepositsByBookingIds(listOf(bookingId))).thenReturn(emptyMap())
        whenever(reviewRepository.findBookingIdsWithReview(listOf(bookingId))).thenReturn(setOf(bookingId))

        val result = bookingQueryService.getMyBookings(clientUser)

        assertTrue(result[0].hasReview)
        assertFalse(result[0].canReview)
    }

    @Test
    fun `buildDto computes canCancel based on clock and status`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertTrue(result.canCancel)
    }

    @Test
    fun `buildDto computes canBookAgain for completed booking with active master and service`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = testBooking(BookingStatus.COMPLETED, master, service)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertTrue(result.canBookAgain)
    }

    @Test
    fun `buildDto returns canBookAgain false when master is inactive`() {
        val master = testMasterProfile().apply { isActive = false }
        val service = testMasterService(master)
        val booking = testBooking(BookingStatus.COMPLETED, master, service)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertFalse(result.canBookAgain)
    }

    @Test
    fun `cancellation message shows free deadline when before window`() {
        val master = testMasterProfile().apply { cancellationWindowHours = 24 }
        val service = testMasterService(master)
        // Booking starts in 48h — well before 24h window
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(49 * 3600L),
            status = BookingStatus.CONFIRMED,
        ).also { setId(it, bookingId) }
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertTrue(result.cancellation.canCancelFree)
        assertTrue(result.cancellation.message.contains("Бесплатная отмена до"))
    }

    @Test
    fun `cancellation message shows penalty when after window`() {
        val master = testMasterProfile().apply { cancellationWindowHours = 24 }
        val service = testMasterService(master)
        // Booking starts in 2h — within 24h window
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(2 * 3600L),
            endsAt = fixedInstant.plusSeconds(3 * 3600L),
            status = BookingStatus.CONFIRMED,
        ).also { setId(it, bookingId) }
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertFalse(result.cancellation.canCancelFree)
        assertTrue(result.cancellation.message.contains("депозит удерживается"))
    }

    // --- Badges ---

    @Test
    fun `buildDto includes experienced badge when 10+ reviews`() {
        // B-BE-H2: rating now read from denormalized cache on master entity,
        // not from per-booking repository call. Set the cache directly.
        val master = testMasterProfile().apply {
            avgRating = java.math.BigDecimal("4.00")
            reviewCount = 15
        }
        val booking = testBooking(BookingStatus.COMPLETED, master = master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertTrue(result.master.badges.contains("experienced"))
        assertFalse(result.master.badges.contains("top_rated"))
    }

    @Test
    fun `buildDto includes top_rated badge when avg rating 4_5 or more`() {
        val master = testMasterProfile().apply {
            avgRating = java.math.BigDecimal("4.80")
            reviewCount = 5
        }
        val booking = testBooking(BookingStatus.COMPLETED, master = master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertTrue(result.master.badges.contains("top_rated"))
        assertFalse(result.master.badges.contains("experienced"))
    }

    // --- buildBadges (moved to MasterBadgeService) ---

    @Test
    fun `MasterBadgeService includes phone_verified when hasVerifiedPhone=true`() {
        val badges = com.qleex.masters.MasterBadgeService.buildBadges(avgRating = null, reviewCount = 0, hasVerifiedPhone = true)

        assertTrue(badges.contains("phone_verified"))
    }

    @Test
    fun `MasterBadgeService excludes phone_verified when hasVerifiedPhone=false`() {
        val badges = com.qleex.masters.MasterBadgeService.buildBadges(avgRating = null, reviewCount = 0, hasVerifiedPhone = false)

        assertFalse(badges.contains("phone_verified"))
    }

    // --- tipBooking ---

    @Test
    fun `tipBooking creates tip for COMPLETED booking`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(paymentCreationService.initiateTip(eq(booking), eq(100 * 100), any())).thenReturn(
            InitiateDepositResult(UUID.randomUUID(), "https://securepay.tinkoff.ru/pay/tip")
        )

        val result = tipCommandService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 100))

        assertNotNull(result.confirmationUrl)
        assertEquals(100, result.amountRubles)
        assertEquals(PaymentStatus.PENDING, result.status)
    }

    @Test
    fun `tipBooking throws when booking not COMPLETED`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            tipCommandService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 100))
        }
    }

    @Test
    fun `tipBooking throws when user is not client`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)

        assertThrows(NotFoundException::class.java) {
            tipCommandService.tipBooking(otherUser, bookingId, CreateTipDto(amountRubles = 100))
        }
    }

    @Test
    fun `tipBooking throws when booking not found`() {
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            tipCommandService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 100))
        }
    }

    @Test
    fun `tipBooking throws when amount below minimum`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        val ex = assertThrows(BusinessRuleException::class.java) {
            tipCommandService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 10))
        }
        assertTrue(ex.message!!.contains("50"))
    }

    @Test
    fun `tipBooking throws when amount exceeds booking price`() {
        val master = testMasterProfile()
        val service = MasterService(master = master, name = "Quick Cut", priceKopecks = 70000, durationMinutes = 30)
        setId(service, serviceId)
        val booking = testBooking(BookingStatus.COMPLETED, master, service)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        // booking price = 700₽, max tip = min(10000, 700) = 700
        val ex = assertThrows(BusinessRuleException::class.java) {
            tipCommandService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 800))
        }
        assertTrue(ex.message!!.contains("700"))
    }

    @Test
    fun `tipBooking throws when amount exceeds max cap`() {
        val master = testMasterProfile()
        val service = MasterService(master = master, name = "Premium", priceKopecks = 5000000, durationMinutes = 120)
        setId(service, serviceId)
        val booking = testBooking(BookingStatus.COMPLETED, master, service)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        // booking price = 50000₽, max tip = min(10000, 50000) = 10000
        val ex = assertThrows(BusinessRuleException::class.java) {
            tipCommandService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 15000))
        }
        assertTrue(ex.message!!.contains("10000"))
    }

    @Test
    fun `tipBooking throws when tip window expired`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.minus(60, ChronoUnit.DAYS),
            endsAt = fixedInstant.minus(60, ChronoUnit.DAYS).plusSeconds(3600),
            status = BookingStatus.COMPLETED,
        ).also { setId(it, bookingId) }
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            tipCommandService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 100))
        }
    }

    @Test
    fun `tipBooking logs audit event`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(paymentCreationService.initiateTip(eq(booking), any(), any())).thenReturn(
            InitiateDepositResult(UUID.randomUUID(), null)
        )

        tipCommandService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 200))

        verify(auditService).log(
            eq("TIP_CREATED"), eq(clientId), eq("BOOKING"), eq(bookingId.toString()),
            argThat { contains("20000") && contains("200000") },
            isNull(), isNull(), isNull(), isNull(),
        )
    }

    // --- Client reputation ---

    @Test
    fun `getMyBookings for MASTER includes client DTO with reputation`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.COMPLETED, master = master)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(bookingRepository.findAllByMasterIdOrderByStartsAtDescIdDesc(eq(masterId), any())).thenReturn(org.springframework.data.domain.PageImpl(listOf(booking)))
        whenever(bookingRepository.countCompletedByClientIdsAndMaster(eq(listOf(clientId)), eq(masterId)))
            .thenReturn(listOf(projectionOf(clientId, 5)))
        whenever(bookingRepository.countNoShowsByClientIds(eq(listOf(clientId))))
            .thenReturn(listOf(projectionOf(clientId, 3)))
        whenever(bookingRepository.countRecentNoShowsByClientIds(eq(listOf(clientId)), any()))
            .thenReturn(listOf(projectionOf(clientId, 2)))
        whenever(bookingRepository.countLateCancellationsByClientIdsSince(eq(listOf(clientId)), any()))
            .thenReturn(listOf(projectionOf(clientId, 4)))

        val result = bookingQueryService.getMyBookings(masterUser)

        assertNotNull(result[0].client)
        val client = result[0].client!!
        assertEquals(5, client.completedBookings)
        assertEquals(3, client.noShowCount)
        assertEquals(2, client.recentNoShowCount)
        assertEquals(4, client.lateCancellationCount)
        assertEquals("HIGH", client.riskLevel)
        assertTrue(client.signals.contains("frequent_no_show"))
        assertTrue(client.signals.contains("frequent_late_cancel"))
        assertEquals("Рекомендуем предоплату", client.actionHint)
    }

    @Test
    fun `getMyBookings for CLIENT has null client DTO`() {
        val booking = testBooking()
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDescIdDesc(eq(clientId), any())).thenReturn(org.springframework.data.domain.PageImpl(listOf(booking)))

        val result = bookingQueryService.getMyBookings(clientUser)

        assertNull(result[0].client)
    }

    @Test
    fun `getBooking as master includes client DTO`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(2L)
        whenever(bookingRepository.countByClientIdAndStatus(clientId, BookingStatus.NO_SHOW)).thenReturn(1L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(1L)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)

        val result = bookingQueryService.getBooking(masterUser, bookingId)

        assertNotNull(result.client)
        assertEquals(2, result.client!!.completedBookings)
        assertEquals(1, result.client!!.noShowCount)
    }

    @Test
    fun `getBooking as client has null client DTO`() {
        val booking = testBooking()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertNull(result.client)
    }

    @Test
    fun `riskLevel HIGH when both no-show and late-cancel flags`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.CONFIRMED, master = master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(0L)
        whenever(bookingRepository.countByClientIdAndStatus(clientId, BookingStatus.NO_SHOW)).thenReturn(5L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(3L)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(4L)

        val result = bookingQueryService.getBooking(masterUser, bookingId)

        assertEquals("HIGH", result.client!!.riskLevel)
    }

    @Test
    fun `riskLevel MEDIUM when only no-show flag`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.CONFIRMED, master = master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(0L)
        whenever(bookingRepository.countByClientIdAndStatus(clientId, BookingStatus.NO_SHOW)).thenReturn(2L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(2L)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)

        val result = bookingQueryService.getBooking(masterUser, bookingId)

        assertEquals("MEDIUM", result.client!!.riskLevel)
    }

    @Test
    fun `signals include trusted_regular when 3+ completed and no flags`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.CONFIRMED, master = master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(5L)
        whenever(bookingRepository.countByClientIdAndStatus(clientId, BookingStatus.NO_SHOW)).thenReturn(0L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)

        val result = bookingQueryService.getBooking(masterUser, bookingId)

        assertEquals("NONE", result.client!!.riskLevel)
        assertTrue(result.client!!.signals.contains("trusted_regular"))
        assertNull(result.client!!.actionHint)
    }

    @Test
    fun `signals include returning_client when 1+ completed and no flags`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.CONFIRMED, master = master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(1L)
        whenever(bookingRepository.countByClientIdAndStatus(clientId, BookingStatus.NO_SHOW)).thenReturn(0L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)

        val result = bookingQueryService.getBooking(masterUser, bookingId)

        assertTrue(result.client!!.signals.contains("returning_client"))
        assertFalse(result.client!!.signals.contains("trusted_regular"))
    }

    @Test
    fun `actionHint set for MEDIUM and HIGH risk`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.CONFIRMED, master = master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(0L)
        whenever(bookingRepository.countByClientIdAndStatus(clientId, BookingStatus.NO_SHOW)).thenReturn(2L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(2L)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)

        val result = bookingQueryService.getBooking(masterUser, bookingId)

        assertEquals("MEDIUM", result.client!!.riskLevel)
        assertEquals("Рекомендуем предоплату", result.client!!.actionHint)
    }

    @Test
    fun `recentNoShowCount uses 365-day window while noShowCount is all-time`() {
        val master = testMasterProfile()
        val booking = testBooking(BookingStatus.CONFIRMED, master = master)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(0L)
        whenever(bookingRepository.countByClientIdAndStatus(clientId, BookingStatus.NO_SHOW)).thenReturn(10L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(1L)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)

        val result = bookingQueryService.getBooking(masterUser, bookingId)

        assertEquals(10, result.client!!.noShowCount)
        assertEquals(1, result.client!!.recentNoShowCount)
        // Only 1 recent no-show < threshold of 2, so no flag
        assertEquals("NONE", result.client!!.riskLevel)
    }

    // --- rescheduleBooking ---

    private val newBookingId = UUID.fromString("00000000-0000-0000-0000-000000000050")

    private fun setupReschedule(
        bookingStatus: BookingStatus = BookingStatus.PENDING,
        cancellationWindowHours: Int = 24,
        startsIn: Long = 48 * 3600L,
        masterActive: Boolean = true,
        serviceActive: Boolean = true,
    ): Pair<Booking, RescheduleBookingDto> {
        val master = testMasterProfile().apply {
            this.cancellationWindowHours = cancellationWindowHours
            this.isActive = masterActive
        }
        val service = testMasterService(master).apply { this.isActive = serviceActive }
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(startsIn),
            endsAt = fixedInstant.plusSeconds(startsIn + 3600L),
            status = bookingStatus,
        ).also { setId(it, bookingId) }

        val newStartsAt = Instant.parse("2025-06-03T10:00:00Z") // Tuesday
        val dto = RescheduleBookingDto(startsAt = newStartsAt)

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        lenient().whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, newBookingId)
            b
        }
        lenient().whenever(bookingRepository.saveAndFlush(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, newBookingId)
            b
        }

        return booking to dto
    }

    @Test
    fun `reschedule success free refund`() {
        val (_, dto) = setupReschedule(startsIn = 48 * 3600L, cancellationWindowHours = 24)
        whenever(paymentCreationService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), "https://pay.example.com"))

        val result = rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)

        assertEquals(ReschedulePaymentAction.REFUNDED_AND_RECHARGED, result.paymentAction)
        assertTrue(result.refundExpected)
        assertTrue(result.requiresNewDeposit)
        verify(bookingFundingReversalService).reverseAll(any(), eq(CancelledBy.CLIENT), eq(false))
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingRescheduled })
        assertEquals(1.0, meterRegistry.counter("bookings.rescheduled").count())
    }

    @Test
    fun `reschedule success late no refund`() {
        val (_, dto) = setupReschedule(startsIn = 2 * 3600L, cancellationWindowHours = 24)
        whenever(paymentCreationService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), "https://pay.example.com"))

        val result = rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)

        assertEquals(ReschedulePaymentAction.RETAINED_AND_RECHARGED, result.paymentAction)
        assertFalse(result.refundExpected)
        assertTrue(result.requiresNewDeposit)
        verify(paymentService, never()).resolvePaymentAction(any(), any(), any())
    }

    @Test
    fun `reschedule publishes BookingRescheduled event with correct data`() {
        val (booking, dto) = setupReschedule()

        rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)

        verify(outboxService).publish(argThat<DomainEvent> {
            this is DomainEvent.BookingRescheduled &&
                this.data.oldBookingId == bookingId &&
                this.data.newBookingId == newBookingId &&
                this.data.oldStartsAt == booking.startsAt &&
                this.data.newStartsAt == dto.startsAt
        })
    }

    @Test
    fun `reschedule writes audit log`() {
        val (_, dto) = setupReschedule()

        rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)

        verify(auditService).log(
            eq("BOOKING_RESCHEDULED"), eq(clientId), eq("BOOKING"), eq(newBookingId.toString()),
            argThat { contains(bookingId.toString()) && contains("refunded") },
            isNull(), isNull(), isNull(), isNull(),
        )
    }

    @Test
    fun `reschedule throws when status is COMPLETED`() {
        val (_, dto) = setupReschedule(bookingStatus = BookingStatus.COMPLETED)

        assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)
        }
    }

    @Test
    fun `reschedule throws when user is not owner`() {
        val (_, dto) = setupReschedule()
        val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)

        assertThrows(NotFoundException::class.java) {
            rescheduleCommandService.rescheduleBooking(otherUser, bookingId, dto)
        }
    }

    @Test
    fun `reschedule throws when same time`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val startsAt = fixedInstant.plusSeconds(48 * 3600L)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = startsAt, endsAt = startsAt.plusSeconds(3600L),
            status = BookingStatus.PENDING,
        ).also { setId(it, bookingId) }
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        val ex = assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, RescheduleBookingDto(startsAt = startsAt))
        }
        assertTrue(ex.message!!.contains("другое время"))
    }

    @Test
    fun `reschedule throws when too soon`() {
        val (_, _) = setupReschedule()
        val tooSoonDto = RescheduleBookingDto(startsAt = fixedInstant.plus(15, ChronoUnit.MINUTES))

        assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, tooSoonDto)
        }
    }

    @Test
    fun `reschedule throws when service inactive`() {
        val (_, dto) = setupReschedule(serviceActive = false)

        assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)
        }
    }

    @Test
    fun `reschedule throws when master inactive`() {
        val (_, dto) = setupReschedule(masterActive = false)

        assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)
        }
    }

    @Test
    fun `reschedule slot taken rollback old booking unchanged`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(49 * 3600L),
            status = BookingStatus.PENDING,
        ).also { setId(it, bookingId) }

        val newStartsAt = Instant.parse("2025-06-03T10:00:00Z")
        val dto = RescheduleBookingDto(startsAt = newStartsAt)

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        // Slot is taken — SlotAvailabilityService rejects BEFORE cancel (bug fix: assert slot first)
        whenever(slotAvailabilityService.assertBookable(any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenThrow(BusinessRuleException("The selected time slot is already taken"))

        assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)
        }
        // Old booking status is unchanged — assertBookable throws before cancel
        assertEquals(BookingStatus.PENDING, booking.status)
    }

    // --- reschedule count limit ---

    @Test
    fun `reschedule count 0 succeeds and new booking has count 1`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 0

        val result = rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)

        assertEquals(1, result.newBooking.reschedule.rescheduleCount)
    }

    @Test
    fun `reschedule count 1 succeeds and new booking has count 2`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 1

        val result = rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)

        assertEquals(2, result.newBooking.reschedule.rescheduleCount)
    }

    @Test
    fun `reschedule count 2 throws MAX_RESCHEDULES_REACHED`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 2

        val ex = assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)
        }
        assertEquals(ErrorCode.MAX_RESCHEDULES_REACHED, ex.errorCode)
        assertTrue(ex.message!!.contains("лимит переносов"))
    }

    @Test
    fun `reschedule old booking keeps original count after reschedule`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 1

        rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)

        assertEquals(1, booking.rescheduleCount)
    }

    @Test
    fun `reschedule validation failure does not increment count`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(49 * 3600L),
            status = BookingStatus.PENDING,
            rescheduleCount = 1,
        ).also { setId(it, bookingId) }

        val newStartsAt = Instant.parse("2025-06-03T10:00:00Z")
        val dto = RescheduleBookingDto(startsAt = newStartsAt)

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        // Slot is taken — SlotAvailabilityService rejects BEFORE cancel (bug fix: assert slot first)
        whenever(slotAvailabilityService.assertBookable(any(), any(), any(), anyOrNull(), anyOrNull()))
            .thenThrow(BusinessRuleException("The selected time slot is already taken"))

        assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)
        }
        // Old booking unchanged — assertBookable throws before cancel
        assertEquals(BookingStatus.PENDING, booking.status)
        assertEquals(1, booking.rescheduleCount)
    }

    @Test
    fun `buildDto count 2 returns MAX_RESCHEDULES blocked reason with remainingReschedules 0`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(49 * 3600L),
            status = BookingStatus.CONFIRMED,
            rescheduleCount = 2,
        ).also { setId(it, bookingId) }
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertFalse(result.canReschedule)
        assertEquals(RescheduleBlockedReason.MAX_RESCHEDULES, result.reschedule.reasonBlocked)
        assertEquals("Достигнут лимит переносов", result.reschedule.reasonBlockedMessage)
        assertEquals(0, result.reschedule.remainingReschedules)
        assertEquals(2, result.reschedule.rescheduleCount)
        assertEquals(2, result.reschedule.maxReschedules)
    }

    @Test
    fun `buildDto count 1 returns no blocked reason with remainingReschedules 1`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(49 * 3600L),
            status = BookingStatus.CONFIRMED,
            rescheduleCount = 1,
        ).also { setId(it, bookingId) }
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertTrue(result.canReschedule)
        assertNull(result.reschedule.reasonBlocked)
        assertEquals(1, result.reschedule.remainingReschedules)
        assertEquals(1, result.reschedule.rescheduleCount)
    }

    @Test
    fun `buildDto blocked reason priority BOOKING_NOT_ACTIVE wins over MAX_RESCHEDULES`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(49 * 3600L),
            status = BookingStatus.CANCELLED,
            rescheduleCount = 2,
        ).also { setId(it, bookingId) }
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertFalse(result.canReschedule)
        assertEquals(RescheduleBlockedReason.BOOKING_NOT_ACTIVE, result.reschedule.reasonBlocked)
    }

    @Test
    fun `concurrent reschedule second attempt sees CANCELLED status and fails`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 0

        // First reschedule succeeds
        rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)

        // After first reschedule, booking status is CANCELLED
        assertEquals(BookingStatus.CANCELLED, booking.status)

        // Second attempt on the same booking — already CANCELLED
        val ex = assertThrows(BusinessRuleException::class.java) {
            rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)
        }
        assertTrue(ex.message!!.contains("CANCELLED"))
    }

    @Test
    fun `rescheduleCount inherited correctly in new booking with all fields preserved`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 1

        val savedBookings = mutableListOf<Booking>()
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, newBookingId)
            savedBookings.add(b)
            b
        }
        whenever(bookingRepository.saveAndFlush(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, newBookingId)
            savedBookings.add(b)
            b
        }

        val result = rescheduleCommandService.rescheduleBooking(clientUser, bookingId, dto)

        // The new booking (last saved with newBookingId) should have count 2
        val newBooking = savedBookings.last { it.id == newBookingId }
        assertEquals(2, newBooking.rescheduleCount)
        assertEquals(booking.client.id, newBooking.client.id)
        assertEquals(booking.master.id, newBooking.master.id)
        assertEquals(booking.service.id, newBooking.service.id)
        assertEquals(booking.paymentMode, newBooking.paymentMode)
        assertEquals(2, result.newBooking.reschedule.rescheduleCount)
    }

    private fun projectionOf(clientId: UUID, count: Long): ClientCountProjection =
        object : ClientCountProjection {
            override fun getClientId(): UUID = clientId
            override fun getCount(): Long = count
        }
}
