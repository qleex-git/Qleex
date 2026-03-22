package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.audit.AuditService
import com.qleex.payments.PaymentAction
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentService
import com.qleex.payments.enums.PaymentMode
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
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class BookingServiceClientArrivedTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var masterServiceRepository: MasterServiceRepository
    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository
    @Mock lateinit var masterScheduleExceptionRepository: com.qleex.masters.repository.MasterScheduleExceptionRepository
    @Mock lateinit var outboxService: OutboxService
    @Mock lateinit var paymentService: PaymentService
    @Mock lateinit var subscriptionService: SubscriptionService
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
    @Mock lateinit var timeBlockRepository: com.qleex.masters.repository.MasterTimeBlockRepository
    @Mock lateinit var slotEngine: com.qleex.bookings.SlotEngine
    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository
    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository
    @Mock lateinit var bookingIntentService: com.qleex.bookings.intent.BookingIntentService

    private lateinit var bookingService: BookingService
    private val meterRegistry = SimpleMeterRegistry()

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

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        profile.platformFeePercent = BigDecimal.ZERO
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    // Clock fixed to 30 min before booking start (within 60 min window)
    private val bookingStartsAt = Instant.parse("2025-06-01T10:00:00Z")
    private val clockTime = bookingStartsAt.minus(java.time.Duration.ofMinutes(30))
    private val clock = Clock.fixed(clockTime, ZoneOffset.UTC)

    private fun testBooking(
        status: BookingStatus = BookingStatus.CONFIRMED,
        startsAt: Instant = bookingStartsAt,
    ): Booking {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = startsAt,
            endsAt = startsAt.plusSeconds(3600),
            status = status,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        setId(booking, bookingId)
        return booking
    }

    @BeforeEach
    fun setUp() {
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
            clock,
        )
    }

    @Test
    fun `markClientArrived changes status to CLIENT_ARRIVED`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveArrivalAction(any())).thenReturn(PaymentAction.NoAction)

        val result = bookingService.markClientArrived(masterUser, bookingId)

        assertEquals(BookingStatus.CLIENT_ARRIVED, result.status)
    }

    @Test
    fun `markClientArrived is idempotent for already CLIENT_ARRIVED`() {
        val booking = testBooking(BookingStatus.CLIENT_ARRIVED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingService.markClientArrived(masterUser, bookingId)

        assertEquals(BookingStatus.CLIENT_ARRIVED, result.status)
        verify(bookingRepository, never()).save(any())
        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `markClientArrived throws for non-CONFIRMED booking`() {
        val booking = testBooking(BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.markClientArrived(masterUser, bookingId)
        }
    }

    @Test
    fun `markClientArrived throws for CANCELLED booking`() {
        val booking = testBooking(BookingStatus.CANCELLED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.markClientArrived(masterUser, bookingId)
        }
    }

    @Test
    fun `markClientArrived throws when too early (more than 60 min before start)`() {
        // Clock is 30 min before start, booking starts 2 hours from clock
        val farFutureStart = clockTime.plusSeconds(7200)
        val booking = testBooking(BookingStatus.CONFIRMED, startsAt = farFutureStart)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            bookingService.markClientArrived(masterUser, bookingId)
        }
    }

    @Test
    fun `markClientArrived throws when booking not owned by master`() {
        val otherMasterUser = testUser(id = UUID.randomUUID(), role = Role.MASTER)
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(NotFoundException::class.java) {
            bookingService.markClientArrived(otherMasterUser, bookingId)
        }
    }

    @Test
    fun `markClientArrived publishes BookingClientArrived event`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveArrivalAction(any())).thenReturn(PaymentAction.NoAction)

        bookingService.markClientArrived(masterUser, bookingId)

        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingClientArrived })
    }

    @Test
    fun `markClientArrived triggers payment capture for TWO_STAGE`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveArrivalAction(any())).thenReturn(PaymentAction.CaptureFull)

        bookingService.markClientArrived(masterUser, bookingId)

        verify(paymentService).executePaymentAction(bookingId, PaymentAction.CaptureFull)
    }

    @Test
    fun `markClientArrived increments counter`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveArrivalAction(any())).thenReturn(PaymentAction.NoAction)

        bookingService.markClientArrived(masterUser, bookingId)

        assertEquals(1.0, meterRegistry.counter("bookings.client_arrived").count())
    }

    @Test
    fun `markClientArrived logs audit event`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveArrivalAction(any())).thenReturn(PaymentAction.NoAction)

        bookingService.markClientArrived(masterUser, bookingId)

        verify(auditService).log(
            eq("CLIENT_ARRIVED"),
            eq(masterUserId),
            eq("BOOKING"),
            eq(bookingId.toString()),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
            isNull(),
        )
    }

    // --- completeBooking from CLIENT_ARRIVED ---

    @Test
    fun `completeBooking from CLIENT_ARRIVED succeeds`() {
        val booking = testBooking(BookingStatus.CLIENT_ARRIVED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingService.completeBooking(masterUser, bookingId)

        assertEquals(BookingStatus.COMPLETED, result.status)
    }

    @Test
    fun `completeBooking is idempotent for already COMPLETED`() {
        val booking = testBooking(BookingStatus.COMPLETED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingService.completeBooking(masterUser, bookingId)

        assertEquals(BookingStatus.COMPLETED, result.status)
        verify(bookingRepository, never()).save(any())
        verify(outboxService, never()).publish(any())
    }

    // --- markNoShow idempotent ---

    @Test
    fun `markNoShow is idempotent for already NO_SHOW`() {
        val booking = testBooking(BookingStatus.NO_SHOW)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingService.markNoShow(masterUser, bookingId)

        assertEquals(BookingStatus.NO_SHOW, result.status)
        verify(bookingRepository, never()).save(any())
        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `markNoShow triggers payment action`() {
        val booking = testBooking(BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveNoShowAction(any())).thenReturn(PaymentAction.NoAction)

        bookingService.markNoShow(masterUser, bookingId)

        verify(paymentService).resolveNoShowAction(any())
        verify(paymentService).executePaymentAction(eq(bookingId), eq(PaymentAction.NoAction))
    }
}
