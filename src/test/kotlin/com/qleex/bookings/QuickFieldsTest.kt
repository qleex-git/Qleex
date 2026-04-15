package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentCreationService
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentQueryService
import com.qleex.payments.PaymentService
import com.qleex.promo.PromoCodeService
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.subscriptions.SubscriptionService
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.waitlist.WaitlistService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.*

@ExtendWith(MockitoExtension::class)
class QuickFieldsTest {

    // =========================================================================
    // 1. BookingNumberFormatter
    // =========================================================================
    @Nested
    inner class BookingNumberFormatterTest {
        @Test
        fun `format 1 returns Q-00001`() {
            assertEquals("Q-00001", BookingNumberFormatter.format(1))
        }

        @Test
        fun `format 42 returns Q-00042`() {
            assertEquals("Q-00042", BookingNumberFormatter.format(42))
        }

        @Test
        fun `format above 5 digits is not truncated`() {
            assertEquals("Q-123456", BookingNumberFormatter.format(123456))
        }
    }

    // =========================================================================
    // 2. TextNormalizer
    // =========================================================================
    @Nested
    inner class TextNormalizerTest {
        @Test
        fun `normalizeOrNull null returns null`() {
            assertNull(TextNormalizer.normalizeOrNull(null))
        }

        @Test
        fun `normalizeOrNull empty returns null`() {
            assertNull(TextNormalizer.normalizeOrNull(""))
        }

        @Test
        fun `normalizeOrNull blank returns null`() {
            assertNull(TextNormalizer.normalizeOrNull("  "))
        }

        @Test
        fun `normalizeOrNull trims and collapses whitespace`() {
            assertEquals("hello world", TextNormalizer.normalizeOrNull("  hello  world  "))
        }

        @Test
        fun `normalizeOrNull truncates to maxLength`() {
            assertEquals("long ", TextNormalizer.normalizeOrNull("long text", 5))
        }

        @Test
        fun `normalizeSocialHandle strips leading at`() {
            assertEquals("user", TextNormalizer.normalizeSocialHandle("@user"))
        }

        @Test
        fun `normalizeSocialHandle keeps bare handle`() {
            assertEquals("user", TextNormalizer.normalizeSocialHandle("user"))
        }

        @Test
        fun `normalizeSocialHandle null returns null`() {
            assertNull(TextNormalizer.normalizeSocialHandle(null))
        }

        @Test
        fun `normalizeSocialHandle empty returns null`() {
            assertNull(TextNormalizer.normalizeSocialHandle(""))
        }
    }

    // =========================================================================
    // 3-5. BookingService — Quick Fields
    // =========================================================================
    @Nested
    inner class BookingServiceQuickFieldsTest {

        @Mock lateinit var bookingRepository: BookingRepository

        @Mock lateinit var masterProfileRepository: MasterProfileRepository

        @Mock lateinit var masterServiceRepository: MasterServiceRepository

        @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

        @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

        @Mock lateinit var outboxService: OutboxService

        @Mock lateinit var paymentService: PaymentService

        @Mock lateinit var paymentCreationService: PaymentCreationService

        @Mock lateinit var paymentQueryService: PaymentQueryService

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

        @Mock lateinit var slotAvailabilityService: SlotAvailabilityService

        @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository

        @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository

        @Mock lateinit var bookingIntentService: com.qleex.bookings.intent.BookingIntentService

        private lateinit var meterRegistry: SimpleMeterRegistry
        private lateinit var bookingReadEnrichmentService: BookingReadEnrichmentService
        private lateinit var bookingService: BookingService
        private lateinit var bookingLifecycleCommandService: BookingLifecycleCommandService
        private lateinit var bookingQueryService: BookingQueryService

        private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z") // Sunday
        private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

        private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
        private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
        private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
        private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

        private val clientUser = testUser(id = clientId, role = Role.CLIENT)
        private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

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

        private fun testMasterService(
            master: MasterProfile = testMasterProfile(),
            autoConfirm: Boolean = false,
        ): MasterService {
            val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60, autoConfirm = autoConfirm)
            setId(ms, serviceId)
            return ms
        }

        private fun testBooking(
            status: BookingStatus = BookingStatus.PENDING,
            master: MasterProfile = testMasterProfile(),
            service: MasterService = testMasterService(master),
            clientRequest: String? = null,
            bookingNumber: Long = 0,
            createdAt: Instant = fixedInstant,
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
                clientRequest = clientRequest,
                bookingNumber = bookingNumber,
            )
            setId(booking, bookingId)
            // Override createdAt via reflection
            val createdAtField = Booking::class.java.getDeclaredField("createdAt")
            createdAtField.isAccessible = true
            createdAtField.set(booking, createdAt)
            return booking
        }

        /** Sunday schedule 09:00-18:00 for the master */
        private fun testSchedule(master: MasterProfile): MasterSchedule =
            MasterSchedule(master = master, dayOfWeek = DayOfWeek.SUNDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))

        @BeforeEach
        fun setUp() {
            meterRegistry = SimpleMeterRegistry()
            bookingReadEnrichmentService = BookingReadEnrichmentService(
                reviewRepository, clientNoteRepository, clientTagAssignmentRepository,
                clientCrmAssembler, chatService, chatPolicy, userAuthIdentityRepository,
                intakeFormRepository, intakeResponseRepository, bookingRepository, fixedClock,
            )
            bookingService = BookingService(
                bookingRepository,
                masterProfileRepository,
                masterServiceRepository,
                outboxService,
                paymentCreationService,
                subscriptionService,
                promoCodeService,
                recurringBookingService,
                serviceBundleResolver,
                waitlistService,
                bookingFundingResolver,
                giftCardService,
                giftCardUsageRepository,
                packageService,
                paymentFlowProperties = PaymentFlowProperties(),
                slotAvailabilityService,
                bookingIntentService,
                bookingReadEnrichmentService,
                salonMasterRepository = mock(),
                meterRegistry,
                fixedClock,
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

            // Default lenient stubs
            lenient().whenever(bookingRepository.nextBookingNumber()).thenReturn(1L)
            lenient().whenever(bookingRepository.countLateCancellationsByClientSince(any(), any())).thenReturn(0L)
            lenient().whenever(bookingRepository.countNoShowsByClientSince(any(), any())).thenReturn(0L)
            lenient().whenever(bookingRepository.save(any<Booking>())).thenAnswer {
                val b = it.arguments[0] as Booking
                if (b.id == null) setId(b, bookingId)
                b
            }
            lenient().whenever(bookingFundingResolver.resolve(any(), anyOrNull(), anyOrNull(), any(), any(), any(), any()))
                .thenReturn(BookingFunding.StandardPayment(200_000))
            lenient().whenever(paymentCreationService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), null))
            lenient().whenever(chatService.getUnreadCountForBookings(any(), any())).thenReturn(emptyMap())
            lenient().whenever(paymentQueryService.findByBookingId(any())).thenReturn(null)
            lenient().whenever(subscriptionService.isPremiumMaster(any())).thenReturn(false)
            lenient().whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
            lenient().whenever(reviewRepository.countByMasterId(any())).thenReturn(0L)
            lenient().whenever(reviewRepository.findBookingIdsWithReview(any())).thenReturn(emptySet())
            lenient().whenever(paymentQueryService.findBookingIdsWithCapturedTip(any())).thenReturn(emptySet())
            lenient().whenever(paymentQueryService.findTipByBookingId(any())).thenReturn(null)
            lenient().whenever(bookingRepository.countNoShowsByClientIds(any())).thenReturn(emptyList())
            lenient().whenever(bookingRepository.countRecentNoShowsByClientIds(any(), any())).thenReturn(emptyList())
            lenient().whenever(bookingRepository.countLateCancellationsByClientIdsSince(any(), any())).thenReturn(emptyList())
            lenient().whenever(bookingRepository.countCompletedByClientIdsAndMaster(any(), any())).thenReturn(emptyList())
            lenient().whenever(bookingRepository.countByClientIdAndStatus(any(), any())).thenReturn(0L)
            lenient().whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(any(), any(), any())).thenReturn(0L)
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

        /** Sets up master + schedule stubs for a valid createBooking call on Sunday */
        private fun stubValidCreateBooking(master: MasterProfile, service: MasterService) {
            whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
            whenever(serviceBundleResolver.resolve(eq(serviceId), anyOrNull(), eq(masterId), anyOrNull(), anyOrNull()))
                .thenReturn(ServiceBundleResolver.ServiceBundle(listOf(service), service.durationMinutes * 60L, service.priceKopecks,
                    listOf(ServiceBundleResolver.ResolvedItem(service, service.priceKopecks, service.durationMinutes, null))))
        }

        // --- 3a. createBooking with clientRequest ---

        @Test
        fun `createBooking passes clientRequest after normalization`() {
            val master = testMasterProfile()
            val service = testMasterService(master)
            stubValidCreateBooking(master, service)

            val startsAt = Instant.parse("2025-06-01T10:00:00Z") // Sunday 10:00
            val dto = CreateBookingDto(
                masterId = masterId,
                serviceId = serviceId,
                startsAt = startsAt,
                clientRequest = "  Please  be   gentle  ",
            )

            val result = bookingService.createBooking(clientUser, dto)

            assertEquals("Please be gentle", result.clientRequest)
        }

        @Test
        fun `createBooking normalizes blank clientRequest to null`() {
            val master = testMasterProfile()
            val service = testMasterService(master)
            stubValidCreateBooking(master, service)

            val startsAt = Instant.parse("2025-06-01T10:00:00Z")
            val dto = CreateBookingDto(
                masterId = masterId,
                serviceId = serviceId,
                startsAt = startsAt,
                clientRequest = "   ",
            )

            val result = bookingService.createBooking(clientUser, dto)

            assertNull(result.clientRequest)
        }

        // --- 3b. createBooking sets bookingNumber ---

        @Test
        fun `createBooking sets bookingNumber from repository sequence`() {
            val master = testMasterProfile()
            val service = testMasterService(master)
            stubValidCreateBooking(master, service)
            whenever(bookingRepository.nextBookingNumber()).thenReturn(42L)

            val startsAt = Instant.parse("2025-06-01T10:00:00Z")
            val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = startsAt)

            val result = bookingService.createBooking(clientUser, dto)

            assertEquals("Q-00042", result.bookingNumber)
        }

        // --- 3c. auto-confirm when service.autoConfirm=true ---

        @Test
        fun `createBooking auto-confirms when service autoConfirm is true`() {
            val master = testMasterProfile()
            val service = testMasterService(master, autoConfirm = true)
            stubValidCreateBooking(master, service)

            val startsAt = Instant.parse("2025-06-01T10:00:00Z")
            val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = startsAt)

            val result = bookingService.createBooking(clientUser, dto)

            assertEquals(BookingStatus.CONFIRMED, result.status)
        }

        // --- 3d. auto-confirm when premium ---

        @Test
        fun `createBooking auto-confirms when master is premium`() {
            val master = testMasterProfile()
            val service = testMasterService(master, autoConfirm = false)
            stubValidCreateBooking(master, service)
            whenever(subscriptionService.isPremiumMaster(masterId)).thenReturn(true)

            val startsAt = Instant.parse("2025-06-01T10:00:00Z")
            val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = startsAt)

            val result = bookingService.createBooking(clientUser, dto)

            assertEquals(BookingStatus.CONFIRMED, result.status)
        }

        // --- 3e. neither auto-confirm nor premium → PENDING ---

        @Test
        fun `createBooking stays PENDING without autoConfirm or premium`() {
            val master = testMasterProfile()
            val service = testMasterService(master, autoConfirm = false)
            stubValidCreateBooking(master, service)

            val startsAt = Instant.parse("2025-06-01T10:00:00Z")
            val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = startsAt)

            val result = bookingService.createBooking(clientUser, dto)

            assertEquals(BookingStatus.PENDING, result.status)
        }

        // --- 3f. rejects beyond maxAdvanceDays ---

        @Test
        fun `createBooking rejects booking beyond maxAdvanceDays`() {
            val master = testMasterProfile().apply { maxAdvanceDays = 7 }
            whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

            // 30 days ahead — well beyond 7-day limit
            val startsAt = fixedInstant.plus(30, ChronoUnit.DAYS)
            val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = startsAt)

            val ex = assertThrows(BusinessRuleException::class.java) {
                bookingService.createBooking(clientUser, dto)
            }
            assertTrue(ex.message!!.contains("7"))
        }

        // --- 3g. rejects when within minAdvanceMinutes ---

        @Test
        fun `createBooking rejects booking within minAdvanceMinutes`() {
            val master = testMasterProfile().apply { minAdvanceMinutes = 60 }
            whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

            // 30 minutes ahead — below 60-min minimum
            val startsAt = fixedInstant.plus(30, ChronoUnit.MINUTES)
            val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId, startsAt = startsAt)

            val ex = assertThrows(BusinessRuleException::class.java) {
                bookingService.createBooking(clientUser, dto)
            }
            assertTrue(ex.message!!.contains("60"))
        }

        // --- 4. confirmBooking updates avgResponseMinutes ---

        @Test
        fun `confirmBooking updates avgResponseMinutes and confirmCount`() {
            val master = testMasterProfile()
            master.avgResponseMinutes = null
            master.confirmCount = 0

            // Booking was created 10 minutes before "now"
            val booking = testBooking(
                status = BookingStatus.PENDING,
                master = master,
                createdAt = fixedInstant.minus(10, ChronoUnit.MINUTES),
            )
            whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
            whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

            bookingLifecycleCommandService.confirmBooking(masterUser, bookingId)

            assertEquals(1, master.confirmCount)
            assertNotNull(master.avgResponseMinutes)
            assertEquals(10.0, master.avgResponseMinutes!!, 0.5)
        }

        @Test
        fun `confirmBooking running average with existing data`() {
            val master = testMasterProfile()
            // Already has 2 confirmations with average 5 min
            master.avgResponseMinutes = 5.0
            master.confirmCount = 2

            // This confirmation took 20 minutes
            val booking = testBooking(
                status = BookingStatus.PENDING,
                master = master,
                createdAt = fixedInstant.minus(20, ChronoUnit.MINUTES),
            )
            whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
            whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

            bookingLifecycleCommandService.confirmBooking(masterUser, bookingId)

            assertEquals(3, master.confirmCount)
            // Expected: (5.0 * 2 + 20.0) / 3 = 30.0 / 3 = 10.0
            assertEquals(10.0, master.avgResponseMinutes!!, 0.5)
        }

        // --- 5. buildDto includes bookingNumber and clientRequest ---

        @Test
        fun `getBooking returns bookingNumber and clientRequest in DTO`() {
            val master = testMasterProfile()
            val service = testMasterService(master)
            val booking = testBooking(
                master = master,
                service = service,
                clientRequest = "Please be gentle",
                bookingNumber = 42,
            )
            whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
            whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

            val result = bookingQueryService.getBooking(clientUser, bookingId)

            assertEquals("Q-00042", result.bookingNumber)
            assertEquals("Please be gentle", result.clientRequest)
        }

        @Test
        fun `getBooking returns empty bookingNumber for zero`() {
            val master = testMasterProfile()
            val service = testMasterService(master)
            val booking = testBooking(
                master = master,
                service = service,
                bookingNumber = 0,
            )
            whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
            whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

            val result = bookingQueryService.getBooking(clientUser, bookingId)

            assertEquals("Q-00000", result.bookingNumber)
        }

        @Test
        fun `getBooking returns null clientRequest when not set`() {
            val master = testMasterProfile()
            val service = testMasterService(master)
            val booking = testBooking(
                master = master,
                service = service,
                clientRequest = null,
                bookingNumber = 1,
            )
            whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
            whenever(reviewRepository.findByBookingId(bookingId)).thenReturn(null)

            val result = bookingQueryService.getBooking(clientUser, bookingId)

            assertNull(result.clientRequest)
            assertEquals("Q-00001", result.bookingNumber)
        }
    }
}
