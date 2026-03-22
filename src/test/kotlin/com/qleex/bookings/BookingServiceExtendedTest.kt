package com.qleex.bookings

import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.audit.AuditService
import com.qleex.payments.DepositOptions
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentService
import com.qleex.promo.PromoCodeService
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.subscriptions.SubscriptionService
import com.qleex.waitlist.WaitlistService
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.mockito.Mockito.lenient
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class BookingServiceExtendedTest {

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
    @Mock lateinit var slotEngine: com.qleex.bookings.SlotEngine
    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository
    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository
    @Mock lateinit var bookingIntentService: com.qleex.bookings.intent.BookingIntentService

    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var bookingService: BookingService

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val newBookingId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val savedMethodId = UUID.fromString("00000000-0000-0000-0000-000000000099")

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

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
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
        lenient().whenever(bookingFundingResolver.resolve(any(), anyOrNull(), anyOrNull(), any(), any(), any(), any()))
            .thenReturn(BookingFunding.StandardPayment(200_000))
        lenient().whenever(paymentService.initiateDeposit(any(), any())).thenReturn(
            InitiateDepositResult(UUID.randomUUID(), null)
        )
        lenient().whenever(paymentService.findByBookingId(any())).thenReturn(null)
        lenient().whenever(chatService.getUnreadCountForBookings(any(), any())).thenReturn(emptyMap())
        lenient().whenever(subscriptionService.isPremiumMaster(any())).thenReturn(false)
        lenient().whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
        lenient().whenever(reviewRepository.countByMasterId(any())).thenReturn(0L)
        lenient().whenever(reviewRepository.findBookingIdsWithReview(any())).thenReturn(emptySet())
        lenient().whenever(paymentService.findBookingIdsWithCapturedTip(any())).thenReturn(emptySet())
        lenient().whenever(paymentService.findTipByBookingId(any())).thenReturn(null)
        lenient().whenever(bookingRepository.countNoShowsByClientIds(any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countRecentNoShowsByClientIds(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countLateCancellationsByClientIdsSince(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countCompletedByClientIdsAndMaster(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countNoShowsByClientSince(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countByClientIdAndStatus(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(any(), any(), any())).thenReturn(0L)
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
        lenient().whenever(bookingRepository.saveAndFlush(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, bookingId)
            b
        }
    }

    /** Stubs all dependencies that createBooking touches, returns (master, service, startsAt). */
    private fun setupCreateBooking(): Instant {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z") // Monday

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolve(eq(serviceId), isNull(), eq(masterId), anyOrNull(), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks,
                listOf(ServiceBundleResolver.ResolvedItem(ms, ms.priceKopecks, ms.durationMinutes, null)))
        )
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, bookingId)
            b
        }

        return startsAt
    }

    @Test
    fun `createBooking passes savedPaymentMethodId to DepositOptions`() {
        val startsAt = setupCreateBooking()
        val dto = CreateBookingDto(
            masterId = masterId,
            serviceId = serviceId,
            startsAt = startsAt,
            savedPaymentMethodId = savedMethodId,
        )

        bookingService.createBooking(clientUser, dto)

        val captor = argumentCaptor<DepositOptions>()
        verify(paymentService).initiateDeposit(any(), captor.capture())
        assertEquals(savedMethodId, captor.firstValue.savedPaymentMethodId)
    }

    @Test
    fun `createBooking passes savePaymentMethod flag to DepositOptions`() {
        val startsAt = setupCreateBooking()
        val dto = CreateBookingDto(
            masterId = masterId,
            serviceId = serviceId,
            startsAt = startsAt,
            savePaymentMethod = true,
        )

        bookingService.createBooking(clientUser, dto)

        val captor = argumentCaptor<DepositOptions>()
        verify(paymentService).initiateDeposit(any(), captor.capture())
        assertTrue(captor.firstValue.savePaymentMethod)
    }

    @Test
    fun `createBooking returns autopay fields in BookingDto`() {
        val startsAt = setupCreateBooking()
        val dto = CreateBookingDto(
            masterId = masterId,
            serviceId = serviceId,
            startsAt = startsAt,
            savedPaymentMethodId = savedMethodId,
        )
        whenever(paymentService.initiateDeposit(any(), any())).thenReturn(
            InitiateDepositResult(
                paymentId = UUID.randomUUID(),
                confirmationUrl = null,
                autopayCompleted = true,
                requiresReconfirmation = false,
            )
        )

        val result = bookingService.createBooking(clientUser, dto)

        assertTrue(result.autopayCompleted)
        assertFalse(result.requiresReconfirmation)
        assertNull(result.reconfirmationIntentId)
    }

    @Test
    fun `rescheduleBooking uses DepositOptions NONE`() {
        val master = testMasterProfile().apply { cancellationWindowHours = 24 }
        val service = testMasterService(master)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(48 * 3600L + 3600L),
            status = BookingStatus.PENDING,
        ).also { setId(it, bookingId) }

        val newStartsAt = Instant.parse("2025-06-03T10:00:00Z") // Tuesday
        val dto = RescheduleBookingDto(startsAt = newStartsAt)

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(emptyList())
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, newBookingId)
            b
        }
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.TUESDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.TUESDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        bookingService.rescheduleBooking(clientUser, bookingId, dto)

        val captor = argumentCaptor<DepositOptions>()
        verify(paymentService).initiateDeposit(any(), captor.capture())
        assertEquals(DepositOptions.NONE, captor.firstValue)
    }
}
