package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.response.ErrorCode
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.audit.AuditService
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentAction
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentService
import com.qleex.payments.enums.PaymentStatus
import com.qleex.promo.PromoCodeService
import com.qleex.promo.entity.PromoCode
import com.qleex.promo.enums.DiscountType
import com.qleex.promo.enums.PromoCodeType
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
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class AdminBookingServiceTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var masterServiceRepository: MasterServiceRepository
    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository
    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository
    @Mock lateinit var outboxService: OutboxService
    @Mock lateinit var paymentService: PaymentService
    @Mock lateinit var promoCodeService: PromoCodeService
    @Mock lateinit var reviewRepository: ReviewRepository
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var recurringBookingService: com.qleex.bookings.recurring.RecurringBookingService
    @Mock lateinit var subscriptionService: SubscriptionService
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
    private val actorId = UUID.fromString("00000000-0000-0000-0000-000000000099")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private val actorUser = testUser(id = actorId, role = Role.ADMIN)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = "UTC")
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
        withPromo: Boolean = false,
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
        if (withPromo) {
            val promo = PromoCode(code = "TEST10", type = PromoCodeType.MARKETING, discountType = DiscountType.PERCENT, discountValue = 10)
            setId(promo, UUID.fromString("00000000-0000-0000-0000-000000000030"))
            booking.promoCode = promo
            booking.discountAmountKopecks = 20000
        }
        return booking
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
        lenient().whenever(paymentService.findByBookingId(any())).thenReturn(null)
        lenient().whenever(chatService.getUnreadCountForBookings(any(), any())).thenReturn(emptyMap())
        lenient().whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
        lenient().whenever(reviewRepository.countByMasterId(any())).thenReturn(0L)
    }

    // --- adminCancelBooking ---

    @Test
    fun `adminCancel pending booking succeeds`() {
        val booking = testBooking(status = BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), eq(CancelledBy.SYSTEM), eq(false)))
            .thenReturn(PaymentAction.NoAction)

        val result = bookingService.adminCancelBooking(bookingId, "Admin test reason", actorUser)

        assertEquals("PENDING", result.oldStatus)
        assertEquals("CANCELLED", result.newStatus)
        assertEquals("ADMIN_CANCEL", result.action)
        assertTrue(result.changed)
        assertEquals("NoAction", result.paymentOutcome)
        assertNull(result.promoOutcome)

        assertEquals(BookingStatus.CANCELLED, booking.status)
        assertEquals(CancelledBy.SYSTEM, booking.cancelledBy)
        assertFalse(booking.isLateCancellation)

        verify(outboxService).publish(argThat<DomainEvent> {
            this is DomainEvent.BookingCancelled && data.initiatedBy == "ADMIN" && data.initiatedByUserId == actorId
        })
        verify(auditService).log(
            eq("ADMIN_CANCEL_BOOKING"), eq(actorId), eq("BOOKING"), eq(bookingId.toString()),
            any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `adminCancel confirmed booking succeeds with refund`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), eq(CancelledBy.SYSTEM), eq(false)))
            .thenReturn(PaymentAction.RefundFull(40000))

        val result = bookingService.adminCancelBooking(bookingId, "Admin cancel confirmed", actorUser)

        assertEquals("CONFIRMED", result.oldStatus)
        assertEquals("CANCELLED", result.newStatus)
        assertTrue(result.changed)
        assertEquals("RefundFull", result.paymentOutcome)
        verify(paymentService).executePaymentAction(bookingId, PaymentAction.RefundFull(40000))
    }

    @Test
    fun `adminCancel clientArrived booking succeeds`() {
        val booking = testBooking(status = BookingStatus.CLIENT_ARRIVED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), eq(CancelledBy.SYSTEM), eq(false)))
            .thenReturn(PaymentAction.VoidAuth)

        val result = bookingService.adminCancelBooking(bookingId, "Admin cancel arrived", actorUser)

        assertEquals("CLIENT_ARRIVED", result.oldStatus)
        assertEquals("CANCELLED", result.newStatus)
        assertTrue(result.changed)
        assertEquals("VoidAuth", result.paymentOutcome)
    }

    @Test
    fun `adminCancel completed booking throws 409`() {
        val booking = testBooking(status = BookingStatus.COMPLETED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.adminCancelBooking(bookingId, "Admin cancel completed", actorUser)
        }
        assertEquals(ErrorCode.BOOKING_INVALID_STATUS_TRANSITION, ex.errorCode)
    }

    @Test
    fun `adminCancel cancelled booking throws 409`() {
        val booking = testBooking(status = BookingStatus.CANCELLED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.adminCancelBooking(bookingId, "Admin cancel again", actorUser)
        }
        assertEquals(ErrorCode.BOOKING_INVALID_STATUS_TRANSITION, ex.errorCode)
    }

    @Test
    fun `adminCancel always sets isLateCancellation false`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        booking.isLateCancellation = true // pre-existing value
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.NoAction)

        bookingService.adminCancelBooking(bookingId, "Admin cancel reason text", actorUser)

        assertFalse(booking.isLateCancellation)
    }

    // --- adminConfirmBooking ---

    @Test
    fun `adminConfirm pending booking succeeds`() {
        val booking = testBooking(status = BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingService.adminConfirmBooking(bookingId, "Admin confirm reason", actorUser)

        assertEquals("PENDING", result.oldStatus)
        assertEquals("CONFIRMED", result.newStatus)
        assertEquals("ADMIN_CONFIRM", result.action)
        assertTrue(result.changed)
        assertNull(result.paymentOutcome)
        assertEquals(BookingStatus.CONFIRMED, booking.status)

        verify(outboxService).publish(argThat<DomainEvent> {
            this is DomainEvent.BookingConfirmed && (this as DomainEvent.BookingConfirmed).data.initiatedBy == "ADMIN"
        })
    }

    @Test
    fun `adminConfirm confirmed booking throws 409`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.adminConfirmBooking(bookingId, "Admin confirm again", actorUser)
        }
        assertEquals(ErrorCode.BOOKING_INVALID_STATUS_TRANSITION, ex.errorCode)
    }

    // --- adminCompleteBooking ---

    @Test
    fun `adminComplete confirmed booking succeeds with promo consumed`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED, withPromo = true)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        val result = bookingService.adminCompleteBooking(bookingId, "Admin complete reason", actorUser)

        assertEquals("CONFIRMED", result.oldStatus)
        assertEquals("COMPLETED", result.newStatus)
        assertEquals("ADMIN_COMPLETE", result.action)
        assertTrue(result.changed)
        assertEquals("CONSUMED", result.promoOutcome)
        assertEquals(BookingStatus.COMPLETED, booking.status)

        verify(promoCodeService).markConsumed(bookingId)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingCompleted })
    }

    @Test
    fun `adminComplete already completed is idempotent`() {
        val booking = testBooking(status = BookingStatus.COMPLETED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingService.adminCompleteBooking(bookingId, "Admin complete again", actorUser)

        assertEquals("COMPLETED", result.oldStatus)
        assertEquals("COMPLETED", result.newStatus)
        assertFalse(result.changed)
        assertNull(result.promoOutcome)

        verify(outboxService, never()).publish(any())
        verify(promoCodeService, never()).markConsumed(any())
    }

    // --- adminMarkNoShow ---

    @Test
    fun `adminNoShow confirmed booking succeeds with payment capture`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED, withPromo = true)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveNoShowAction(any())).thenReturn(PaymentAction.CaptureDeposit(40000))

        val result = bookingService.adminMarkNoShow(bookingId, "Admin no-show reason", actorUser)

        assertEquals("CONFIRMED", result.oldStatus)
        assertEquals("NO_SHOW", result.newStatus)
        assertEquals("ADMIN_NO_SHOW", result.action)
        assertTrue(result.changed)
        assertEquals("CaptureDeposit", result.paymentOutcome)
        assertEquals("CONSUMED", result.promoOutcome)
        assertEquals(BookingStatus.NO_SHOW, booking.status)

        verify(paymentService).executePaymentAction(bookingId, PaymentAction.CaptureDeposit(40000))
        verify(promoCodeService).markConsumed(bookingId)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingNoShow })
    }

    @Test
    fun `adminNoShow already noShow is idempotent`() {
        val booking = testBooking(status = BookingStatus.NO_SHOW)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))

        val result = bookingService.adminMarkNoShow(bookingId, "Admin no-show again", actorUser)

        assertFalse(result.changed)
        assertEquals("NO_SHOW", result.oldStatus)
        verify(outboxService, never()).publish(any())
        verify(paymentService, never()).executePaymentAction(any(), any())
    }

    // --- Payment edge cases ---

    @Test
    fun `adminCancel with promo returns promo on full refund`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED, withPromo = true)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.RefundFull(40000))

        val result = bookingService.adminCancelBooking(bookingId, "Admin cancel with promo", actorUser)

        assertEquals("RETURNED", result.promoOutcome)
        verify(promoCodeService).returnOnCancel(eq(bookingId), any())
    }

    @Test
    fun `adminCancel with promo consumes on partial refund`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED, withPromo = true)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any()))
            .thenReturn(PaymentAction.CaptureDeposit(40000))

        val result = bookingService.adminCancelBooking(bookingId, "Admin cancel partial refund", actorUser)

        assertEquals("CONSUMED", result.promoOutcome)
        verify(promoCodeService).markConsumed(bookingId)
    }

    // --- Audit & metadata ---

    @Test
    fun `adminCancel domain event contains initiatedBy ADMIN`() {
        val booking = testBooking(status = BookingStatus.PENDING)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.NoAction)

        bookingService.adminCancelBooking(bookingId, "Admin domain event test", actorUser)

        verify(outboxService).publish(argThat<DomainEvent> {
            this is DomainEvent.BookingCancelled && data.initiatedBy == "ADMIN" && data.initiatedByUserId == actorId
        })
    }

    @Test
    fun `adminCancel audit log contains actor, reason, oldStatus, newStatus, paymentOutcome`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.NoAction)

        bookingService.adminCancelBooking(bookingId, "Audit test reason", actorUser)

        val captor = argumentCaptor<String>()
        verify(auditService).log(
            eq("ADMIN_CANCEL_BOOKING"), eq(actorId), eq("BOOKING"), eq(bookingId.toString()),
            captor.capture(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
        val metadata = captor.firstValue
        assertTrue(metadata.contains("CONFIRMED"))
        assertTrue(metadata.contains("CANCELLED"))
        assertTrue(metadata.contains("Audit test reason"))
        assertTrue(metadata.contains("NoAction"))
    }
}
