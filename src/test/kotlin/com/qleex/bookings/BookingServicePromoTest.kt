package com.qleex.bookings

import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.audit.AuditService
import com.qleex.payments.*
import com.qleex.payments.enums.PaymentMode
import com.qleex.payments.enums.PaymentStatus
import com.qleex.promo.ApplyPromoResult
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
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.mockito.Mockito.lenient
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class BookingServicePromoTest {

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
    @Mock lateinit var slotAvailabilityService: SlotAvailabilityService
    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository
    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository
    @Mock lateinit var bookingIntentService: com.qleex.bookings.intent.BookingIntentService

    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var bookingReadEnrichmentService: BookingReadEnrichmentService
    private lateinit var bookingService: BookingService
    private lateinit var bookingLifecycleCommandService: BookingLifecycleCommandService
    private lateinit var bookingQueryService: BookingQueryService

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val promoId = UUID.fromString("00000000-0000-0000-0000-000000000050")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = "UTC")
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200_000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    private fun testPromoCode(): PromoCode {
        val promo = PromoCode(
            code = "FRIEND10", type = PromoCodeType.REFERRAL_FRIEND,
            discountType = DiscountType.PERCENT, discountValue = 10,
        )
        setId(promo, promoId)
        return promo
    }

    private fun testBooking(
        status: BookingStatus = BookingStatus.PENDING,
        master: MasterProfile = testMasterProfile(),
        service: MasterService = testMasterService(master),
        promoCode: PromoCode? = null,
        discountAmountKopecks: Int = 0,
    ): Booking {
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status,
            paymentMode = PaymentMode.FULL_CARD,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
            promoCode = promoCode,
            discountAmountKopecks = discountAmountKopecks,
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
        bookingService = BookingService(
            bookingRepository, masterProfileRepository, masterServiceRepository,
            outboxService, paymentService, subscriptionService,
            promoCodeService, auditService, recurringBookingService,
            serviceBundleResolver, bookingServiceItemRepository,
            waitlistService, bookingFundingResolver,
            giftCardService, giftCardUsageRepository, packageService,
            paymentFlowProperties = PaymentFlowProperties(fullCardEnabled = true),
            slotAvailabilityService, bookingIntentService, bookingReadEnrichmentService, meterRegistry, fixedClock,
        )
        bookingLifecycleCommandService = BookingLifecycleCommandService(
            bookingRepository, paymentService, outboxService, auditService,
            promoCodeService, giftCardService, packageService,
            bookingReadEnrichmentService, com.qleex.bookings.policy.BookingLifecyclePolicy(),
            meterRegistry, fixedClock,
        )
        bookingQueryService = BookingQueryService(
            bookingRepository, masterProfileRepository, paymentService,
            bookingServiceItemRepository, bookingReadEnrichmentService,
            reviewRepository, userAuthIdentityRepository, fixedClock,
        )
        lenient().whenever(bookingFundingResolver.resolve(any(), anyOrNull(), anyOrNull(), any(), any(), any(), any()))
            .thenReturn(BookingFunding.StandardPayment(200_000))
        lenient().whenever(paymentService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), null))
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
        lenient().whenever(bookingRepository.saveAndFlush(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, bookingId)
            b
        }
    }

    private fun stubForCreateBooking(startsAt: Instant = Instant.parse("2025-06-02T10:00:00Z")) {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolve(eq(serviceId), anyOrNull(), eq(masterId), anyOrNull(), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks,
                listOf(ServiceBundleResolver.ResolvedItem(ms, ms.priceKopecks, ms.durationMinutes, null)))
        )
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            setId(b, bookingId)
            b
        }
    }

    // --- createBooking with promo ---

    @Test
    fun `createBooking with valid promo applies discount`() {
        stubForCreateBooking()
        val promo = testPromoCode()
        whenever(promoCodeService.applyToBooking(eq(clientId), eq("FRIEND10"), any(), eq(200_000)))
            .thenReturn(ApplyPromoResult(promoCode = promo, discountKopecks = 20_000))

        val dto = CreateBookingDto(
            masterId = masterId, serviceId = serviceId,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            paymentMode = PaymentMode.FULL_CARD,
            promoCode = "FRIEND10",
        )

        val result = bookingService.createBooking(clientUser, dto)

        verify(promoCodeService).applyToBooking(eq(clientId), eq("FRIEND10"), any(), eq(200_000))
        // Booking saved: saveAndFlush (initial) + save (service items cascade) + save (after promo)
        verify(bookingRepository).saveAndFlush(any<Booking>())
        verify(bookingRepository, times(2)).save(any<Booking>())
    }

    @Test
    fun `createBooking without promo does not call promoService`() {
        stubForCreateBooking()

        val dto = CreateBookingDto(
            masterId = masterId, serviceId = serviceId,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            paymentMode = PaymentMode.FULL_CARD,
        )

        bookingService.createBooking(clientUser, dto)

        verify(promoCodeService, never()).applyToBooking(any(), any(), any(), any())
        // Booking saved: saveAndFlush (initial) + save (service items cascade)
        verify(bookingRepository).saveAndFlush(any<Booking>())
        verify(bookingRepository).save(any<Booking>())
    }

    @Test
    fun `createBooking promo with DEPOSIT_PLUS_CASH throws`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolve(eq(serviceId), anyOrNull(), eq(masterId), anyOrNull(), anyOrNull())).thenReturn(
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks,
                listOf(ServiceBundleResolver.ResolvedItem(ms, ms.priceKopecks, ms.durationMinutes, null)))
        )
        val dto = CreateBookingDto(
            masterId = masterId, serviceId = serviceId,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            paymentMode = PaymentMode.DEPOSIT_PLUS_CASH,
            promoCode = "FRIEND10",
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, dto)
        }
        assertTrue(ex.message!!.contains("картой"))
    }

    @Test
    fun `createBooking invalid promo throws before payment`() {
        stubForCreateBooking()
        whenever(promoCodeService.applyToBooking(eq(clientId), eq("INVALID"), any(), eq(200_000)))
            .thenThrow(BusinessRuleException("Промокод не найден"))

        val dto = CreateBookingDto(
            masterId = masterId, serviceId = serviceId,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            paymentMode = PaymentMode.FULL_CARD,
            promoCode = "INVALID",
        )

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, dto)
        }
    }

    // --- cancel with promo ---

    @Test
    fun `cancel VoidAuth returns promo usage`() {
        val promo = testPromoCode()
        val booking = testBooking(status = BookingStatus.CONFIRMED, promoCode = promo, discountAmountKopecks = 20_000)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.VoidAuth)

        bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto())

        verify(promoCodeService).returnOnCancel(eq(bookingId), eq("VoidAuth"))
    }

    @Test
    fun `cancel RefundFull returns promo usage`() {
        val promo = testPromoCode()
        val booking = testBooking(status = BookingStatus.CONFIRMED, promoCode = promo, discountAmountKopecks = 20_000)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.RefundFull(200_000))

        bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto())

        verify(promoCodeService).returnOnCancel(eq(bookingId), eq("RefundFull"))
    }

    @Test
    fun `cancel NoAction returns promo usage`() {
        val promo = testPromoCode()
        val booking = testBooking(status = BookingStatus.PENDING, promoCode = promo, discountAmountKopecks = 20_000)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.NoAction)

        bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto())

        verify(promoCodeService).returnOnCancel(eq(bookingId), eq("NoAction"))
    }

    @Test
    fun `cancel CaptureDeposit consumes promo usage`() {
        val promo = testPromoCode()
        val booking = testBooking(status = BookingStatus.CONFIRMED, promoCode = promo, discountAmountKopecks = 20_000)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.CaptureDeposit(40_000))

        bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto())

        verify(promoCodeService).markConsumed(bookingId)
    }

    @Test
    fun `cancel RefundPartial consumes promo usage`() {
        val promo = testPromoCode()
        val booking = testBooking(status = BookingStatus.CONFIRMED, promoCode = promo, discountAmountKopecks = 20_000)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.RefundPartial(100_000))

        bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto())

        verify(promoCodeService).markConsumed(bookingId)
    }

    @Test
    fun `cancel without promo does not call promoService`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolvePaymentAction(any(), any(), any())).thenReturn(PaymentAction.NoAction)

        bookingLifecycleCommandService.cancelBooking(clientUser, bookingId, CancelBookingDto())

        verify(promoCodeService, never()).returnOnCancel(any(), any())
        verify(promoCodeService, never()).markConsumed(any())
    }

    // --- complete ---

    @Test
    fun `complete consumes promo usage`() {
        val promo = testPromoCode()
        val booking = testBooking(status = BookingStatus.CONFIRMED, promoCode = promo, discountAmountKopecks = 20_000)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        bookingLifecycleCommandService.completeBooking(masterUser, bookingId)

        verify(promoCodeService).markConsumed(bookingId)
    }

    @Test
    fun `complete without promo does not call promoService`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        bookingLifecycleCommandService.completeBooking(masterUser, bookingId)

        verify(promoCodeService, never()).markConsumed(any())
    }

    // --- noShow ---

    @Test
    fun `noShow consumes promo usage`() {
        val promo = testPromoCode()
        val booking = testBooking(status = BookingStatus.CONFIRMED, promoCode = promo, discountAmountKopecks = 20_000)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveNoShowAction(any())).thenReturn(PaymentAction.NoAction)

        bookingLifecycleCommandService.markNoShow(masterUser, bookingId)

        verify(promoCodeService).markConsumed(bookingId)
    }

    @Test
    fun `noShow without promo does not call promoService`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveNoShowAction(any())).thenReturn(PaymentAction.NoAction)

        bookingLifecycleCommandService.markNoShow(masterUser, bookingId)

        verify(promoCodeService, never()).markConsumed(any())
    }

    // --- buildDto promo ---

    @Test
    fun `getBooking includes promo in response`() {
        val promo = testPromoCode()
        val booking = testBooking(status = BookingStatus.CONFIRMED, promoCode = promo, discountAmountKopecks = 20_000)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        lenient().whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)
        lenient().whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(any(), any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countByClientIdAndStatus(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countNoShowsByClientSince(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countLateCancellationsByClientSince(any(), any())).thenReturn(0L)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertNotNull(result.promo)
        assertEquals("FRIEND10", result.promo!!.code)
        assertEquals(200, result.promo!!.discountRubles) // 20000 kopecks / 100
        assertEquals(promoId, result.promo!!.promoCodeId)
    }

    @Test
    fun `getBooking without promo has null promo`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        lenient().whenever(reviewRepository.existsByBookingId(bookingId)).thenReturn(false)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertNull(result.promo)
    }
}
