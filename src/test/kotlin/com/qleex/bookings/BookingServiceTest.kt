package com.qleex.bookings

import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.dto.ReschedulePaymentAction
import com.qleex.bookings.enums.RescheduleBlockedReason
import com.qleex.common.response.ErrorCode
import com.qleex.payments.PaymentAction
import com.qleex.promo.PromoCodeService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.ClientCountProjection
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.exception.NotFoundException
import org.springframework.security.access.AccessDeniedException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.audit.AuditService
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentService
import com.qleex.payments.dto.CreateTipDto
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.subscriptions.SubscriptionService
import com.qleex.waitlist.WaitlistService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.mockito.Mockito.lenient
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.*

@ExtendWith(MockitoExtension::class)
class BookingServiceTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var masterServiceRepository: MasterServiceRepository
    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository
    @Mock lateinit var masterScheduleExceptionRepository: com.qleex.masters.repository.MasterScheduleExceptionRepository
    @Mock lateinit var outboxService: OutboxService
    @Mock lateinit var paymentService: PaymentService
    @Mock lateinit var promoCodeService: PromoCodeService
    @Mock lateinit var reviewRepository: ReviewRepository
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var subscriptionService: SubscriptionService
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
    @Mock lateinit var timeBlockRepository: com.qleex.masters.repository.MasterTimeBlockRepository
    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository
    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository
    @Mock lateinit var bookingIntentService: com.qleex.bookings.intent.BookingIntentService
    private lateinit var slotEngine: SlotEngine

    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var bookingService: BookingService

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
        slotEngine = SlotEngine(fixedClock)
        bookingService = BookingService(
            bookingRepository,
            masterProfileRepository,
            masterServiceRepository,
            masterScheduleRepository,
            masterScheduleExceptionRepository,
            outboxService,
            paymentService,
            subscriptionService,
            promoCodeService,
            reviewRepository,
            auditService,
            recurringBookingService,
            serviceBundleResolver,
            bookingServiceItemRepository,
            clientNoteRepository,
            clientTagAssignmentRepository,
            clientCrmAssembler,
            chatService,
            chatPolicy,
            waitlistService,
            userAuthIdentityRepository,
            bookingFundingResolver,
            bookingFundingReversalService,
            giftCardService,
            giftCardUsageRepository,
            packageService,
            paymentFlowProperties = PaymentFlowProperties(),
            timeBlockRepository,
            slotEngine,
            intakeFormRepository,
            intakeResponseRepository,
            bookingIntentService,
            meterRegistry,
            fixedClock,
        )
        // Default stubs — lenient because not every test reaches these calls
        lenient().whenever(bookingFundingResolver.resolve(any(), anyOrNull(), anyOrNull(), any(), any(), any(), any()))
            .thenReturn(BookingFunding.StandardPayment(200_000))
        lenient().whenever(chatService.getUnreadCountForBookings(any(), any())).thenReturn(emptyMap())
        lenient().whenever(paymentService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), null))
        lenient().whenever(paymentService.findByBookingId(any())).thenReturn(null)
        lenient().whenever(subscriptionService.isPremiumMaster(any())).thenReturn(false)
        lenient().whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
        lenient().whenever(reviewRepository.countByMasterId(any())).thenReturn(0L)
        lenient().whenever(reviewRepository.findBookingIdsWithReview(any())).thenReturn(emptySet())
        lenient().whenever(paymentService.findBookingIdsWithCapturedTip(any())).thenReturn(emptySet())
        lenient().whenever(paymentService.findTipByBookingId(any())).thenReturn(null)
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
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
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
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
    }

    @Test
    fun `createBooking throws when time slot overlaps`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z") // Monday
        val existingBooking = testBooking(master = master, service = ms)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        // Schedule validation passes, now check overlap
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(Booking(
                client = clientUser, master = master, service = ms,
                startsAt = Instant.parse("2025-06-02T10:00:00Z"),
                endsAt = Instant.parse("2025-06-02T11:00:00Z"),
            ).also { setId(it, UUID.randomUUID()) }))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
    }

    // --- confirmBooking ---

    @Test
    fun `confirmBooking changes status to CONFIRMED`() {
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingService.confirmBooking(masterUser, bookingId)

        assertEquals(BookingStatus.CONFIRMED, result.status)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingConfirmed })
    }

    @Test
    fun `confirmBooking throws when not PENDING`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) { bookingService.confirmBooking(masterUser, bookingId) }
    }

    @Test
    fun `confirmBooking throws when master is not the owner`() {
        val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.MASTER)
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(NotFoundException::class.java) { bookingService.confirmBooking(otherUser, bookingId) }
    }

    // --- cancelBooking ---

    @Test
    fun `cancelBooking by client sets CANCELLED and CLIENT`() {
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingService.cancelBooking(clientUser, bookingId, CancelBookingDto("Changed plans"))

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

        val result = bookingService.cancelBooking(masterUser, bookingId, CancelBookingDto("Sick day"))

        assertEquals(BookingStatus.CANCELLED, result.status)
        assertEquals(CancelledBy.MASTER, result.cancelledBy)
    }

    @Test
    fun `cancelBooking throws when booking already completed`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.cancelBooking(clientUser, bookingId, CancelBookingDto())
        }
    }

    @Test
    fun `cancelBooking throws AccessDeniedException when user is not related`() {
        val strangerUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(AccessDeniedException::class.java) {
            bookingService.cancelBooking(strangerUser, bookingId, CancelBookingDto())
        }
    }

    // --- completeBooking ---

    @Test
    fun `completeBooking changes status to COMPLETED`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingService.completeBooking(masterUser, bookingId)

        assertEquals(BookingStatus.COMPLETED, result.status)
    }

    @Test
    fun `completeBooking publishes BOOKING_COMPLETED event`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        bookingService.completeBooking(masterUser, bookingId)

        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingCompleted })
    }

    @Test
    fun `completeBooking throws when not CONFIRMED or CLIENT_ARRIVED`() {
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) { bookingService.completeBooking(masterUser, bookingId) }
        verify(outboxService, never()).publish(any())
    }

    // --- markNoShow ---

    @Test
    fun `markNoShow changes status to NO_SHOW`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingService.markNoShow(masterUser, bookingId)

        assertEquals(BookingStatus.NO_SHOW, result.status)
    }

    @Test
    fun `markNoShow publishes BOOKING_NO_SHOW event`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        bookingService.markNoShow(masterUser, bookingId)

        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingNoShow })
    }

    @Test
    fun `markNoShow throws when not CONFIRMED`() {
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) { bookingService.markNoShow(masterUser, bookingId) }
        verify(outboxService, never()).publish(any())
    }

    // --- getMyBookings ---

    @Test
    fun `getMyBookings returns client bookings for CLIENT role`() {
        val booking = testBooking()
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDesc(clientId)).thenReturn(listOf(booking))

        val result = bookingService.getMyBookings(clientUser)

        assertEquals(1, result.size)
        assertEquals(bookingId, result[0].id)
    }

    @Test
    fun `getMyBookings returns master bookings for MASTER role`() {
        val master = testMasterProfile()
        val booking = testBooking(master = master)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(bookingRepository.findAllByMasterIdOrderByStartsAtDesc(masterId)).thenReturn(listOf(booking))

        val result = bookingService.getMyBookings(masterUser)

        assertEquals(1, result.size)
    }

    @Test
    fun `getMyBookings returns empty list when master has no profile`() {
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(null)

        val result = bookingService.getMyBookings(masterUser)

        assertTrue(result.isEmpty())
    }

    // --- getBooking ---

    @Test
    fun `getBooking returns booking for client`() {
        val booking = testBooking()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingService.getBooking(clientUser, bookingId)

        assertEquals(bookingId, result.id)
    }

    @Test
    fun `getBooking returns booking for master`() {
        val booking = testBooking()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingService.getBooking(masterUser, bookingId)

        assertEquals(bookingId, result.id)
    }

    @Test
    fun `getBooking throws for unrelated user`() {
        val stranger = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)
        val booking = testBooking()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(NotFoundException::class.java) { bookingService.getBooking(stranger, bookingId) }
    }

    @Test
    fun `getBooking includes depositConfirmationUrl from PENDING payment record`() {
        val booking = testBooking()
        val payment = mock<Payment>()
        whenever(payment.status).thenReturn(PaymentStatus.PENDING)
        whenever(payment.confirmationUrl).thenReturn("https://securepay.tinkoff.ru/api-pages/v2/payment-confirm/epl?orderId=abc")
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(paymentService.findByBookingId(bookingId)).thenReturn(payment)
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingService.getBooking(clientUser, bookingId)

        assertEquals("https://securepay.tinkoff.ru/api-pages/v2/payment-confirm/epl?orderId=abc", result.depositConfirmationUrl)
    }

    // --- getAvailableSlots ---

    @Test
    fun `getAvailableSlots returns available slots`() {
        val master = testMasterProfile()
        val ms = testMasterService(master).apply { durationMinutes = 30 }
        val date = LocalDate.of(2025, 6, 2) // Monday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), 30 * 60L, ms.priceKopecks)
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(12, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = bookingService.getAvailableSlots(masterId, date, listOf(serviceId))

        // 10:00-12:00 with 30 min service, 15 min step = 7 slots (10:00, 10:15, 10:30, 10:45, 11:00, 11:15, 11:30)
        assertEquals(7, slots.size)
        assertEquals(Instant.parse("2025-06-02T10:00:00Z"), slots[0].startsAt)
        assertEquals(Instant.parse("2025-06-02T10:30:00Z"), slots[0].endsAt)
        assertEquals(Instant.parse("2025-06-02T11:30:00Z"), slots[6].startsAt)
    }

    @Test
    fun `getAvailableSlots excludes occupied slots`() {
        val master = testMasterProfile()
        val ms = testMasterService(master).apply { durationMinutes = 60 }
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), 60 * 60L, ms.priceKopecks)
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(13, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        // Existing booking 11:00-12:00
        val existingBooking = Booking(
            client = clientUser, master = master, service = ms,
            startsAt = Instant.parse("2025-06-02T11:00:00Z"),
            endsAt = Instant.parse("2025-06-02T12:00:00Z"),
        ).also { setId(it, UUID.randomUUID()) }
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(existingBooking))

        val slots = bookingService.getAvailableSlots(masterId, date, listOf(serviceId))

        // 10:00-13:00, 60 min service, 15 min step = 9 candidates
        // Occupied: 11:00-12:00. Candidates overlapping: 10:15,10:30,10:45,11:00,11:15,11:30,11:45 blocked.
        // Free: 10:00 (10:00-11:00), 12:00 (12:00-13:00) = 2
        assertEquals(2, slots.size)
        assertEquals(Instant.parse("2025-06-02T10:00:00Z"), slots[0].startsAt)
        assertEquals(Instant.parse("2025-06-02T12:00:00Z"), slots[1].startsAt)
    }

    @Test
    fun `getAvailableSlots returns empty when no schedule for day`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val date = LocalDate.of(2025, 6, 1) // Sunday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks)
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = bookingService.getAvailableSlots(masterId, date, listOf(serviceId))

        assertTrue(slots.isEmpty())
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

        val result = bookingService.cancelBooking(clientUser, bookingId, CancelBookingDto("Too late"))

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

        val result = bookingService.cancelBooking(clientUser, bookingId, CancelBookingDto("Early cancel"))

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

        val result = bookingService.cancelBooking(masterUser, bookingId, CancelBookingDto("Sick"))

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

        val result = bookingService.cancelBooking(clientUser, bookingId, CancelBookingDto("Changed plans"))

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
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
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
        assertTrue(ex.message!!.contains("no-shows"))
    }

    @Test
    fun `createBooking succeeds when no-shows below limit`() {
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(2L)
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            setId(b, bookingId)
            b
        }

        val result = bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))

        assertEquals(bookingId, result.id)
    }

    // --- PREMIUM auto-confirm ---

    @Test
    fun `createBooking auto-confirms for PREMIUM master`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(subscriptionService.isPremiumMaster(masterId)).thenReturn(true)
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            setId(b, bookingId)
            b
        }

        val result = bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))

        assertEquals(BookingStatus.CONFIRMED, result.status)
    }

    // --- Timezone support ---

    @Test
    fun `getAvailableSlots returns slots in Europe Moscow timezone`() {
        // Europe/Moscow = UTC+3. Schedule 10:00-12:00 local → 07:00-09:00 UTC
        val master = testMasterProfile(timezone = "Europe/Moscow")
        val ms = testMasterService(master).apply { durationMinutes = 30 }
        val date = LocalDate.of(2025, 6, 2) // Monday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), 30 * 60L, ms.priceKopecks)
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(12, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = bookingService.getAvailableSlots(masterId, date, listOf(serviceId))

        // 10:00-12:00 Moscow, 30 min service, 15 min step = 7 slots
        assertEquals(7, slots.size)
        // 10:00 Moscow = 07:00 UTC
        assertEquals(Instant.parse("2025-06-02T07:00:00Z"), slots[0].startsAt)
        assertEquals(Instant.parse("2025-06-02T07:30:00Z"), slots[0].endsAt)
        assertEquals(Instant.parse("2025-06-02T08:30:00Z"), slots[6].startsAt)
    }

    @Test
    fun `getAvailableSlots returns slots in America New_York timezone`() {
        // America/New_York = UTC-4 (EDT in June). Schedule 10:00-12:00 local → 14:00-16:00 UTC
        val master = testMasterProfile(timezone = "America/New_York")
        val ms = testMasterService(master).apply { durationMinutes = 60 }
        val date = LocalDate.of(2025, 6, 2) // Monday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), 60 * 60L, ms.priceKopecks)
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(12, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = bookingService.getAvailableSlots(masterId, date, listOf(serviceId))

        // 10:00-12:00 NY, 60 min service, 15 min step = 5 slots (10:00,10:15,10:30,10:45,11:00)
        assertEquals(5, slots.size)
        // 10:00 NY = 14:00 UTC
        assertEquals(Instant.parse("2025-06-02T14:00:00Z"), slots[0].startsAt)
        assertEquals(Instant.parse("2025-06-02T15:00:00Z"), slots[4].startsAt)
    }

    @Test
    fun `createBooking validates schedule in master timezone`() {
        // Asia/Tokyo = UTC+9. 2025-06-02T00:00:00Z = 2025-06-02T09:00 Tokyo → within 09:00-18:00
        val master = testMasterProfile(timezone = "Asia/Tokyo")
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T00:00:00Z") // 09:00 Tokyo Monday

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            setId(b, bookingId)
            b
        }

        val result = bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))

        assertEquals(bookingId, result.id)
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
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.SUNDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.SUNDAY, startTime = LocalTime.of(8, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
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
    fun `getAvailableSlots throws BusinessRuleException for invalid timezone`() {
        val master = testMasterProfile(timezone = "Invalid/Zone")
        val ms = testMasterService(master)
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks)
        )

        assertThrows(BusinessRuleException::class.java) {
            bookingService.getAvailableSlots(masterId, date, listOf(serviceId))
        }
    }

    @Test
    fun `createBooking throws BusinessRuleException for invalid master timezone`() {
        val master = testMasterProfile(timezone = "Invalid/Zone")
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
    }

    @Test
    fun `getAvailableSlots handles midnight boundary across timezones`() {
        // America/New_York = UTC-4 (EDT). Evening schedule 20:00-23:00 local.
        // For date 2025-06-02 (Monday): 20:00 NY = 2025-06-03T00:00:00Z, 23:00 NY = 2025-06-03T03:00:00Z
        val master = testMasterProfile(timezone = "America/New_York")
        val ms = testMasterService(master).apply { durationMinutes = 60 }
        val date = LocalDate.of(2025, 6, 2) // Monday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId)), eq(masterId), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), 60 * 60L, ms.priceKopecks)
        )
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(20, 0), endTime = LocalTime.of(23, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = bookingService.getAvailableSlots(masterId, date, listOf(serviceId))

        // 3 hours, 60 min service, 15 min step = 9 slots: 20:00-22:00 at 15 min intervals
        assertEquals(9, slots.size)
        assertEquals(Instant.parse("2025-06-03T00:00:00Z"), slots[0].startsAt)
        assertEquals(Instant.parse("2025-06-03T00:15:00Z"), slots[1].startsAt)
        assertEquals(Instant.parse("2025-06-03T02:00:00Z"), slots[8].startsAt)
    }

    // --- Enriched DTO / batch / action booleans ---

    @Test
    fun `getMyBookings batch fetches payments`() {
        val booking = testBooking()
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDesc(clientId)).thenReturn(listOf(booking))
        whenever(paymentService.findDepositsByBookingIds(listOf(bookingId))).thenReturn(emptyMap())

        bookingService.getMyBookings(clientUser)

        verify(paymentService).findDepositsByBookingIds(listOf(bookingId))
        verify(paymentService, never()).findByBookingId(any())
    }

    @Test
    fun `getMyBookings returns correct hasReview and canReview flags`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDesc(clientId)).thenReturn(listOf(booking))
        whenever(paymentService.findDepositsByBookingIds(listOf(bookingId))).thenReturn(emptyMap())
        whenever(reviewRepository.findBookingIdsWithReview(listOf(bookingId))).thenReturn(setOf(bookingId))

        val result = bookingService.getMyBookings(clientUser)

        assertTrue(result[0].hasReview)
        assertFalse(result[0].canReview)
    }

    @Test
    fun `buildDto computes canCancel based on clock and status`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingService.getBooking(clientUser, bookingId)

        assertTrue(result.canCancel)
    }

    @Test
    fun `buildDto computes canBookAgain for completed booking with active master and service`() {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = testBooking(BookingStatus.COMPLETED, master, service)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingService.getBooking(clientUser, bookingId)

        assertTrue(result.canBookAgain)
    }

    @Test
    fun `buildDto returns canBookAgain false when master is inactive`() {
        val master = testMasterProfile().apply { isActive = false }
        val service = testMasterService(master)
        val booking = testBooking(BookingStatus.COMPLETED, master, service)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingService.getBooking(clientUser, bookingId)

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
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingService.getBooking(clientUser, bookingId)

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
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingService.getBooking(clientUser, bookingId)

        assertFalse(result.cancellation.canCancelFree)
        assertTrue(result.cancellation.message.contains("депозит удерживается"))
    }

    // --- Badges ---

    @Test
    fun `buildDto includes experienced badge when 10+ reviews`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(4.0)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(15L)

        val result = bookingService.getBooking(clientUser, bookingId)

        assertTrue(result.master.badges.contains("experienced"))
        assertFalse(result.master.badges.contains("top_rated"))
    }

    @Test
    fun `buildDto includes top_rated badge when avg rating 4_5 or more`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(4.8)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(5L)

        val result = bookingService.getBooking(clientUser, bookingId)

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
        whenever(paymentService.initiateTip(eq(booking), eq(100 * 100), any())).thenReturn(
            InitiateDepositResult(UUID.randomUUID(), "https://securepay.tinkoff.ru/pay/tip")
        )

        val result = bookingService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 100))

        assertNotNull(result.confirmationUrl)
        assertEquals(100, result.amountRubles)
        assertEquals(PaymentStatus.PENDING, result.status)
    }

    @Test
    fun `tipBooking throws when booking not COMPLETED`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 100))
        }
    }

    @Test
    fun `tipBooking throws when user is not client`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)

        assertThrows(NotFoundException::class.java) {
            bookingService.tipBooking(otherUser, bookingId, CreateTipDto(amountRubles = 100))
        }
    }

    @Test
    fun `tipBooking throws when booking not found`() {
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) {
            bookingService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 100))
        }
    }

    @Test
    fun `tipBooking throws when amount below minimum`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 10))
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
            bookingService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 800))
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
            bookingService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 15000))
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
            bookingService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 100))
        }
    }

    @Test
    fun `tipBooking logs audit event`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(paymentService.initiateTip(eq(booking), any(), any())).thenReturn(
            InitiateDepositResult(UUID.randomUUID(), null)
        )

        bookingService.tipBooking(clientUser, bookingId, CreateTipDto(amountRubles = 200))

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
        whenever(bookingRepository.findAllByMasterIdOrderByStartsAtDesc(masterId)).thenReturn(listOf(booking))
        whenever(bookingRepository.countCompletedByClientIdsAndMaster(eq(listOf(clientId)), eq(masterId)))
            .thenReturn(listOf(projectionOf(clientId, 5)))
        whenever(bookingRepository.countNoShowsByClientIds(eq(listOf(clientId))))
            .thenReturn(listOf(projectionOf(clientId, 3)))
        whenever(bookingRepository.countRecentNoShowsByClientIds(eq(listOf(clientId)), any()))
            .thenReturn(listOf(projectionOf(clientId, 2)))
        whenever(bookingRepository.countLateCancellationsByClientIdsSince(eq(listOf(clientId)), any()))
            .thenReturn(listOf(projectionOf(clientId, 4)))

        val result = bookingService.getMyBookings(masterUser)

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
        whenever(bookingRepository.findAllByClientIdOrderByStartsAtDesc(clientId)).thenReturn(listOf(booking))

        val result = bookingService.getMyBookings(clientUser)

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

        val result = bookingService.getBooking(masterUser, bookingId)

        assertNotNull(result.client)
        assertEquals(2, result.client!!.completedBookings)
        assertEquals(1, result.client!!.noShowCount)
    }

    @Test
    fun `getBooking as client has null client DTO`() {
        val booking = testBooking()
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingService.getBooking(clientUser, bookingId)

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

        val result = bookingService.getBooking(masterUser, bookingId)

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

        val result = bookingService.getBooking(masterUser, bookingId)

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

        val result = bookingService.getBooking(masterUser, bookingId)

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

        val result = bookingService.getBooking(masterUser, bookingId)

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

        val result = bookingService.getBooking(masterUser, bookingId)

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

        val result = bookingService.getBooking(masterUser, bookingId)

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
        lenient().whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.TUESDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.TUESDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        lenient().whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        return booking to dto
    }

    @Test
    fun `reschedule success free refund`() {
        val (_, dto) = setupReschedule(startsIn = 48 * 3600L, cancellationWindowHours = 24)
        whenever(paymentService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), "https://pay.example.com"))
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.VoidAuth)

        val result = bookingService.rescheduleBooking(clientUser, bookingId, dto)

        assertEquals(ReschedulePaymentAction.REFUNDED_AND_RECHARGED, result.paymentAction)
        assertTrue(result.refundExpected)
        assertTrue(result.requiresNewDeposit)
        verify(paymentService).resolvePaymentAction(any(), eq(CancelledBy.CLIENT), eq(false))
        verify(paymentService).executePaymentAction(eq(bookingId), eq(PaymentAction.VoidAuth))
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingRescheduled })
        assertEquals(1.0, meterRegistry.counter("bookings.rescheduled").count())
    }

    @Test
    fun `reschedule success late no refund`() {
        val (_, dto) = setupReschedule(startsIn = 2 * 3600L, cancellationWindowHours = 24)
        whenever(paymentService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), "https://pay.example.com"))

        val result = bookingService.rescheduleBooking(clientUser, bookingId, dto)

        assertEquals(ReschedulePaymentAction.RETAINED_AND_RECHARGED, result.paymentAction)
        assertFalse(result.refundExpected)
        assertTrue(result.requiresNewDeposit)
        verify(paymentService, never()).resolvePaymentAction(any(), any(), any())
    }

    @Test
    fun `reschedule publishes BookingRescheduled event with correct data`() {
        val (booking, dto) = setupReschedule()

        bookingService.rescheduleBooking(clientUser, bookingId, dto)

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

        bookingService.rescheduleBooking(clientUser, bookingId, dto)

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
            bookingService.rescheduleBooking(clientUser, bookingId, dto)
        }
    }

    @Test
    fun `reschedule throws when user is not owner`() {
        val (_, dto) = setupReschedule()
        val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)

        assertThrows(NotFoundException::class.java) {
            bookingService.rescheduleBooking(otherUser, bookingId, dto)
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
            bookingService.rescheduleBooking(clientUser, bookingId, RescheduleBookingDto(startsAt = startsAt))
        }
        assertTrue(ex.message!!.contains("другое время"))
    }

    @Test
    fun `reschedule throws when too soon`() {
        val (_, _) = setupReschedule()
        val tooSoonDto = RescheduleBookingDto(startsAt = fixedInstant.plus(15, ChronoUnit.MINUTES))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.rescheduleBooking(clientUser, bookingId, tooSoonDto)
        }
    }

    @Test
    fun `reschedule throws when service inactive`() {
        val (_, dto) = setupReschedule(serviceActive = false)

        assertThrows(BusinessRuleException::class.java) {
            bookingService.rescheduleBooking(clientUser, bookingId, dto)
        }
    }

    @Test
    fun `reschedule throws when master inactive`() {
        val (_, dto) = setupReschedule(masterActive = false)

        assertThrows(BusinessRuleException::class.java) {
            bookingService.rescheduleBooking(clientUser, bookingId, dto)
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
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.TUESDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.TUESDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        // Slot is taken
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(Booking(
                client = testUser(id = UUID.randomUUID(), role = Role.CLIENT),
                master = master, service = service,
                startsAt = newStartsAt, endsAt = newStartsAt.plusSeconds(3600),
            ).also { setId(it, UUID.randomUUID()) }))

        // In a real @Transactional, this would rollback. We verify the exception is thrown.
        assertThrows(BusinessRuleException::class.java) {
            bookingService.rescheduleBooking(clientUser, bookingId, dto)
        }
        // In unit tests without real transactions, we can't verify rollback,
        // but we verify the exception type ensures @Transactional will rollback.
    }

    // --- reschedule count limit ---

    @Test
    fun `reschedule count 0 succeeds and new booking has count 1`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 0

        val result = bookingService.rescheduleBooking(clientUser, bookingId, dto)

        assertEquals(1, result.newBooking.reschedule.rescheduleCount)
    }

    @Test
    fun `reschedule count 1 succeeds and new booking has count 2`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 1

        val result = bookingService.rescheduleBooking(clientUser, bookingId, dto)

        assertEquals(2, result.newBooking.reschedule.rescheduleCount)
    }

    @Test
    fun `reschedule count 2 throws MAX_RESCHEDULES_REACHED`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 2

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.rescheduleBooking(clientUser, bookingId, dto)
        }
        assertEquals(ErrorCode.MAX_RESCHEDULES_REACHED, ex.errorCode)
        assertTrue(ex.message!!.contains("лимит переносов"))
    }

    @Test
    fun `reschedule old booking keeps original count after reschedule`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 1

        bookingService.rescheduleBooking(clientUser, bookingId, dto)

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
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.TUESDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.TUESDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        // Slot is taken
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(Booking(
                client = testUser(id = UUID.randomUUID(), role = Role.CLIENT),
                master = master, service = service,
                startsAt = newStartsAt, endsAt = newStartsAt.plusSeconds(3600),
            ).also { setId(it, UUID.randomUUID()) }))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.rescheduleBooking(clientUser, bookingId, dto)
        }
        // In a real @Transactional, the old booking status change would be rolled back.
        // The rescheduleCount on the old booking itself was never mutated.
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
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingService.getBooking(clientUser, bookingId)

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
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingService.getBooking(clientUser, bookingId)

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
        whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingService.getBooking(clientUser, bookingId)

        assertFalse(result.canReschedule)
        assertEquals(RescheduleBlockedReason.BOOKING_NOT_ACTIVE, result.reschedule.reasonBlocked)
    }

    @Test
    fun `concurrent reschedule second attempt sees CANCELLED status and fails`() {
        val (booking, dto) = setupReschedule()
        booking.rescheduleCount = 0

        // First reschedule succeeds
        bookingService.rescheduleBooking(clientUser, bookingId, dto)

        // After first reschedule, booking status is CANCELLED
        assertEquals(BookingStatus.CANCELLED, booking.status)

        // Second attempt on the same booking — already CANCELLED
        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.rescheduleBooking(clientUser, bookingId, dto)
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

        val result = bookingService.rescheduleBooking(clientUser, bookingId, dto)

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
