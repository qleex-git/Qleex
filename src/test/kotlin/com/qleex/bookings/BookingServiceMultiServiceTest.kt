package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.bot.dto.toNotificationData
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
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class BookingServiceMultiServiceTest {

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

    @Mock lateinit var recurringBookingService: com.qleex.bookings.recurring.RecurringBookingService

    @Mock lateinit var serviceBundleResolver: ServiceBundleResolver

    @Mock lateinit var bookingServiceItemRepository: BookingServiceItemRepository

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

    @Mock private lateinit var recurringBreakExpander: com.qleex.masters.RecurringBreakExpander

    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository

    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository

    @Mock lateinit var bookingIntentService: com.qleex.bookings.intent.BookingIntentService

    private lateinit var slotEngine: SlotEngine
    private lateinit var slotAvailabilityService: SlotAvailabilityService
    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var bookingReadEnrichmentService: BookingReadEnrichmentService
    private lateinit var bookingService: BookingService
    private lateinit var rescheduleCommandService: RescheduleCommandService
    private lateinit var bookingQueryService: BookingQueryService
    private lateinit var tipCommandService: TipCommandService

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId1 = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val serviceId2 = UUID.fromString("00000000-0000-0000-0000-000000000021")
    private val serviceId3 = UUID.fromString("00000000-0000-0000-0000-000000000022")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val newBookingId = UUID.fromString("00000000-0000-0000-0000-000000000050")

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

    private fun testService(id: UUID, name: String, priceKopecks: Long, durationMinutes: Int): MasterService {
        val master = testMasterProfile()
        val ms = MasterService(master = master, name = name, priceKopecks = priceKopecks, durationMinutes = durationMinutes)
        setId(ms, id)
        return ms
    }

    private val svc1 = testService(serviceId1, "Стрижка", 200000L, 60)
    private val svc2 = testService(serviceId2, "Окрашивание", 500000L, 120)
    private val svc3 = testService(serviceId3, "Укладка", 100000L, 30)

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        slotEngine = SlotEngine(fixedClock)
        slotAvailabilityService = SlotAvailabilityService(
            masterProfileRepository, masterScheduleRepository, masterScheduleExceptionRepository,
            bookingRepository, timeBlockRepository, serviceBundleResolver, slotEngine,
            salonMasterRepository = mock(), salonMasterScheduleRepository = mock(), salonMasterServiceRepository = mock(),
            salonMasterExceptionRepository = mock(), salonMasterTimeBlockRepository = mock(),
            recurringBreakExpander, fixedClock,
        )
        bookingReadEnrichmentService = BookingReadEnrichmentService(
            reviewRepository, clientNoteRepository, clientTagAssignmentRepository,
            clientCrmAssembler, chatService, chatPolicy, userAuthIdentityRepository,
            intakeFormRepository, intakeResponseRepository, bookingRepository, fixedClock,
        )
        val pfp = PaymentFlowProperties(enabled = true, fullCardEnabled = true)
        val pff = com.qleex.payments.PaymentsFeatureFlag(pfp)
        bookingService = BookingService(
            bookingRepository, masterProfileRepository, masterServiceRepository,
            outboxService, paymentCreationService,
            promoCodeService, recurringBookingService,
            serviceBundleResolver,
            waitlistService, bookingFundingResolver,
            giftCardService, giftCardUsageRepository, packageService,
            paymentFlowProperties = pfp, paymentsFlag = pff, slotAvailabilityService, bookingIntentService,
            bookingReadEnrichmentService, salonMasterRepository = mock(),
            emailVerificationGuard = mock(),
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
        bookingQueryService = BookingQueryService(
            bookingRepository, masterProfileRepository, paymentQueryService,
            bookingServiceItemRepository, bookingReadEnrichmentService,
            reviewRepository, userAuthIdentityRepository, fixedClock,
        )
        tipCommandService = TipCommandService(
            bookingRepository, paymentCreationService, pff, auditService,
            tools.jackson.databind.json.JsonMapper.builder().build(), fixedClock,
        )
        lenient().whenever(bookingFundingResolver.resolve(any(), anyOrNull(), anyOrNull(), any(), any(), any(), any()))
            .thenReturn(BookingFunding.StandardPayment(200_000))
        lenient().whenever(paymentCreationService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), null))
        lenient().whenever(paymentQueryService.findByBookingId(any())).thenReturn(null)
        lenient().whenever(chatService.getUnreadCountForBookings(any(), any())).thenReturn(emptyMap())
        lenient().whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
        lenient().whenever(reviewRepository.countByMasterId(any())).thenReturn(0L)
        lenient().whenever(reviewRepository.findBookingIdsWithReview(any())).thenReturn(emptySet())
        lenient().whenever(paymentQueryService.findBookingIdsWithCapturedTip(any())).thenReturn(emptySet())
        lenient().whenever(paymentQueryService.findTipByBookingId(any())).thenReturn(null)
        lenient().whenever(bookingRepository.countNoShowsByClientIds(any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countRecentNoShowsByClientIds(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countLateCancellationsByClientIdsSince(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countCompletedByClientIdsAndMaster(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.countNoShowsByClientSince(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countByClientIdAndStatus(any(), any())).thenReturn(0L)
        lenient().whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(any(), any(), any())).thenReturn(0L)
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

    private fun stubCreateBooking(bundle: ServiceBundleResolver.ServiceBundle) {
        val master = testMasterProfile()
        val startsAt = Instant.parse("2025-06-02T10:00:00Z") // Monday

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolve(any(), anyOrNull(), eq(masterId), anyOrNull(), anyOrNull())).thenReturn(bundle)
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, bookingId)
            b
        }
    }

    // ── Create booking ─────────────────────────────────────────────────────────

    @Test
    fun `single service backward compat — 1 serviceItem correct endsAt and price`() {
        val bundle = ServiceBundleResolver.ServiceBundle(listOf(svc1), 3600L, 200000,
            listOf(ServiceBundleResolver.ResolvedItem(svc1, 200000, 60, null)))
        stubCreateBooking(bundle)

        val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId1, startsAt = Instant.parse("2025-06-02T10:00:00Z"))
        val result = bookingService.createBooking(clientUser, dto)

        assertEquals(Instant.parse("2025-06-02T11:00:00Z"), result.endsAt)
        // Verify service items were added
        val captured = argumentCaptor<Booking>()
        verify(bookingRepository, atLeast(1)).save(captured.capture())
        val savedBooking = captured.allValues.last()
        assertEquals(1, savedBooking.serviceItems.size)
        assertEquals("Стрижка", savedBooking.serviceItems[0].serviceName)
    }

    @Test
    fun `two services — endsAt is sum of durations, price is sum`() {
        val bundle = ServiceBundleResolver.ServiceBundle(listOf(svc1, svc2), 180 * 60L, 700000,
            listOf(ServiceBundleResolver.ResolvedItem(svc1, 200000, 60, null), ServiceBundleResolver.ResolvedItem(svc2, 500000, 120, null)))
        stubCreateBooking(bundle)

        val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId1, startsAt = Instant.parse("2025-06-02T10:00:00Z"), additionalServiceIds = listOf(serviceId2))
        val result = bookingService.createBooking(clientUser, dto)

        assertEquals(Instant.parse("2025-06-02T13:00:00Z"), result.endsAt)
        val captured = argumentCaptor<Booking>()
        verify(bookingRepository, atLeast(1)).save(captured.capture())
        val savedBooking = captured.allValues.last()
        assertEquals(2, savedBooking.serviceItems.size)
        assertEquals(0, savedBooking.serviceItems[0].sortOrder)
        assertEquals(1, savedBooking.serviceItems[1].sortOrder)
        assertEquals(200000, savedBooking.serviceItems[0].priceKopecks)
        assertEquals(500000, savedBooking.serviceItems[1].priceKopecks)
    }

    @Test
    fun `three services — correct totals`() {
        val bundle = ServiceBundleResolver.ServiceBundle(listOf(svc1, svc2, svc3), 210 * 60L, 800000,
            listOf(ServiceBundleResolver.ResolvedItem(svc1, 200000, 60, null), ServiceBundleResolver.ResolvedItem(svc2, 500000, 120, null), ServiceBundleResolver.ResolvedItem(svc3, 100000, 30, null)))
        stubCreateBooking(bundle)

        val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId1, startsAt = Instant.parse("2025-06-02T10:00:00Z"), additionalServiceIds = listOf(serviceId2, serviceId3))
        val result = bookingService.createBooking(clientUser, dto)

        assertEquals(Instant.parse("2025-06-02T13:30:00Z"), result.endsAt)
        val captured = argumentCaptor<Booking>()
        verify(bookingRepository, atLeast(1)).save(captured.capture())
        assertEquals(3, captured.allValues.last().serviceItems.size)
    }

    @Test
    fun `primary invariant — booking service FK matches first item`() {
        val bundle = ServiceBundleResolver.ServiceBundle(listOf(svc1, svc2), 180 * 60L, 700000,
            listOf(ServiceBundleResolver.ResolvedItem(svc1, 200000, 60, null), ServiceBundleResolver.ResolvedItem(svc2, 500000, 120, null)))
        stubCreateBooking(bundle)

        val dto = CreateBookingDto(masterId = masterId, serviceId = serviceId1, startsAt = Instant.parse("2025-06-02T10:00:00Z"), additionalServiceIds = listOf(serviceId2))
        bookingService.createBooking(clientUser, dto)

        val captured = argumentCaptor<Booking>()
        verify(bookingRepository, atLeast(1)).save(captured.capture())
        val booking = captured.firstValue
        assertEquals(serviceId1, booking.service.id)
        val lastSave = captured.allValues.last()
        assertEquals(serviceId1, lastSave.serviceItems[0].service?.id)
    }

    @Test
    fun `multi-service recurring throws`() {
        val master = testMasterProfile()
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))

        val dto = CreateBookingDto(
            masterId = masterId, serviceId = serviceId1,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            additionalServiceIds = listOf(serviceId2),
            recurring = com.qleex.bookings.recurring.dto.RecurringBookingOptions(intervalWeeks = 2),
        )

        assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, dto)
        }
    }

    // ── Slots ──────────────────────────────────────────────────────────────────

    @Test
    fun `getAvailableSlots single serviceId backward compat`() {
        val master = testMasterProfile()
        val bundle = ServiceBundleResolver.ServiceBundle(listOf(svc1), 3600L, 200000)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId1)), eq(masterId), anyOrNull())).thenReturn(bundle)
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = testMasterProfile(), dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(13, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = slotAvailabilityService.getAvailableSlots(masterId, LocalDate.of(2025, 6, 2), listOf(serviceId1))

        // 10:00-13:00, 60 min service, 15 min step = 9 slots
        assertEquals(9, slots.size)
    }

    @Test
    fun `getAvailableSlots multiple services — fewer slots due to longer duration`() {
        val master = testMasterProfile()
        // 60 + 120 = 180 min total
        val bundle = ServiceBundleResolver.ServiceBundle(listOf(svc1, svc2), 180 * 60L, 700000)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceBundleResolver.resolveForSlots(eq(listOf(serviceId1, serviceId2)), eq(masterId), anyOrNull())).thenReturn(bundle)
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = testMasterProfile(), dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = slotAvailabilityService.getAvailableSlots(masterId, LocalDate.of(2025, 6, 2), listOf(serviceId1, serviceId2))

        // 9:00-18:00 = 9h = 540 min. 180 min service. Last start: 15:00. At 15-min steps: (15:00-9:00)/15+1 = 25 slots
        assertEquals(25, slots.size)
        assertEquals(Instant.parse("2025-06-02T09:00:00Z"), slots.first().startsAt)
        assertEquals(Instant.parse("2025-06-02T15:00:00Z"), slots.last().startsAt)
    }

    // ── Reschedule ─────────────────────────────────────────────────────────────

    @Test
    fun `reschedule carries over all serviceItems with snapshot values`() {
        val master = testMasterProfile().apply { cancellationWindowHours = 24 }
        val service = testService(serviceId1, "Стрижка", 200000, 60)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(48 * 3600L + 180 * 60L),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = 700000,
        ).also { setId(it, bookingId) }

        val oldItems = listOf(
            BookingServiceItem(booking = booking, service = svc1, serviceName = "Стрижка", priceKopecks = 200000, durationMinutes = 60, sortOrder = 0),
            BookingServiceItem(booking = booking, service = svc2, serviceName = "Окрашивание", priceKopecks = 500000, durationMinutes = 120, sortOrder = 1),
        )

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(oldItems)
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, newBookingId)
            b
        }
        whenever(bookingRepository.saveAndFlush(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, newBookingId)
            b
        }
        val newStartsAt = Instant.parse("2025-06-03T10:00:00Z") // Tuesday
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.TUESDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.TUESDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val result = rescheduleCommandService.rescheduleBooking(clientUser, bookingId, RescheduleBookingDto(startsAt = newStartsAt))

        val captured = argumentCaptor<Booking>()
        verify(bookingRepository, atLeast(1)).save(captured.capture())
        val capturedFlush = argumentCaptor<Booking>()
        verify(bookingRepository).saveAndFlush(capturedFlush.capture())
        val allSaved = captured.allValues + capturedFlush.allValues
        val newBooking = allSaved.find { it.id == newBookingId }!!
        assertEquals(2, newBooking.serviceItems.size)
        assertEquals("Стрижка", newBooking.serviceItems[0].serviceName)
        assertEquals("Окрашивание", newBooking.serviceItems[1].serviceName)
        assertEquals(200000, newBooking.serviceItems[0].priceKopecks)
        assertEquals(500000, newBooking.serviceItems[1].priceKopecks)
        // Uses snapshot duration: 60 + 120 = 180 min
        assertEquals(newStartsAt.plusSeconds(180 * 60L), result.newBooking.endsAt)
        // Uses snapshot price
        assertEquals(700000, newBooking.servicePriceSnapshotKopecks)
    }

    @Test
    fun `reschedule uses original snapshot not live service values`() {
        val master = testMasterProfile().apply { cancellationWindowHours = 24 }
        val service = testService(serviceId1, "Стрижка", 200000, 60)
        // Simulate: live service price has changed to 300000
        service.priceKopecks = 300000
        service.durationMinutes = 90

        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.plusSeconds(48 * 3600L),
            endsAt = fixedInstant.plusSeconds(48 * 3600L + 3600L),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = 200000,
        ).also { setId(it, bookingId) }

        val oldItems = listOf(
            BookingServiceItem(booking = booking, service = svc1, serviceName = "Стрижка", priceKopecks = 200000, durationMinutes = 60, sortOrder = 0),
        )

        whenever(bookingRepository.findByIdForUpdate(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(oldItems)
        whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, newBookingId)
            b
        }
        whenever(bookingRepository.saveAndFlush(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) setId(b, newBookingId)
            b
        }
        val newStartsAt = Instant.parse("2025-06-03T10:00:00Z")
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.TUESDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.TUESDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val result = rescheduleCommandService.rescheduleBooking(clientUser, bookingId, RescheduleBookingDto(startsAt = newStartsAt))

        // Should use snapshot duration 60 min, not live 90 min
        assertEquals(newStartsAt.plusSeconds(3600L), result.newBooking.endsAt)
        val captured = argumentCaptor<Booking>()
        verify(bookingRepository, atLeast(1)).save(captured.capture())
        val capturedFlush = argumentCaptor<Booking>()
        verify(bookingRepository).saveAndFlush(capturedFlush.capture())
        val allSaved = captured.allValues + capturedFlush.allValues
        val newBooking = allSaved.find { it.id == newBookingId }!!
        // Snapshot price preserved
        assertEquals(200000, newBooking.servicePriceSnapshotKopecks)
    }

    // ── DTO ────────────────────────────────────────────────────────────────────

    @Test
    fun `services list populated from serviceItems`() {
        val master = testMasterProfile()
        val service = testService(serviceId1, "Стрижка", 200000, 60)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T13:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = 700000,
        ).also { setId(it, bookingId) }

        val items = listOf(
            BookingServiceItem(booking = booking, service = svc1, serviceName = "Стрижка", priceKopecks = 200000, durationMinutes = 60, sortOrder = 0),
            BookingServiceItem(booking = booking, service = svc2, serviceName = "Окрашивание", priceKopecks = 500000, durationMinutes = 120, sortOrder = 1),
        )

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(items)

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertEquals(2, result.services.size)
        assertEquals(serviceId1, result.services[0].serviceId)
        assertEquals("Стрижка", result.services[0].title)
        assertEquals(2000, result.services[0].price)
        assertEquals(serviceId2, result.services[1].serviceId)
        assertEquals("Окрашивание", result.services[1].title)
        assertEquals(5000, result.services[1].price)
    }

    @Test
    fun `fallback to primary when no items loaded`() {
        val master = testMasterProfile()
        val service = testService(serviceId1, "Стрижка", 200000, 60)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = 200000,
        ).also { setId(it, bookingId) }

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(emptyList())

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertEquals(1, result.services.size)
        assertEquals(serviceId1, result.services[0].serviceId)
        assertEquals("Стрижка", result.services[0].title)
    }

    @Test
    fun `BookingServiceItemDto serviceId is service catalog ID not line-item row ID`() {
        val master = testMasterProfile()
        val service = testService(serviceId1, "Стрижка", 200000, 60)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = 200000,
        ).also { setId(it, bookingId) }

        val lineItemId = UUID.randomUUID()
        val item = BookingServiceItem(
            booking = booking, service = svc1, serviceName = "Стрижка",
            priceKopecks = 200000, durationMinutes = 60, sortOrder = 0,
        ).also { setId(it, lineItemId) }

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(listOf(item))

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        // serviceId should be the catalog service ID, not the line-item row ID
        assertEquals(serviceId1, result.services[0].serviceId)
        assertNotEquals(lineItemId, result.services[0].serviceId)
    }

    @Test
    fun `BookingServiceItemDto serviceId is null when service deleted`() {
        val master = testMasterProfile()
        val service = testService(serviceId1, "Стрижка", 200000, 60)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = 200000,
        ).also { setId(it, bookingId) }

        // Service was deleted → null
        val item = BookingServiceItem(
            booking = booking, service = null, serviceName = "Deleted Service",
            priceKopecks = 200000, durationMinutes = 60, sortOrder = 0,
        )

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(listOf(item))

        val result = bookingQueryService.getBooking(clientUser, bookingId)

        assertNull(result.services[0].serviceId)
        assertEquals("Deleted Service", result.services[0].title)
    }

    // ── Tip ────────────────────────────────────────────────────────────────────

    @Test
    fun `tipBooking max tip uses servicePriceSnapshotKopecks`() {
        val master = testMasterProfile()
        val service = testService(serviceId1, "Стрижка", 200000, 60)
        // Live price is higher, but snapshot is lower
        service.priceKopecks = 500000

        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = fixedInstant.minusSeconds(3600),
            endsAt = fixedInstant,
            status = BookingStatus.COMPLETED,
            servicePriceSnapshotKopecks = 200000, // 2000₽
        ).also { setId(it, bookingId) }

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        // Try to tip 3000₽ (which would be ok with live price 5000₽, but not with snapshot 2000₽)
        val ex = assertThrows(BusinessRuleException::class.java) {
            tipCommandService.tipBooking(clientUser, bookingId, com.qleex.payments.dto.CreateTipDto(amountRubles = 3000))
        }
        assertTrue(ex.message!!.contains("Максимальные чаевые"))
    }

    // ── Notifications ──────────────────────────────────────────────────────────

    @Test
    fun `toNotificationData multi-service joins names`() {
        val master = testMasterProfile()
        val service = testService(serviceId1, "Стрижка", 200000, 60)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T13:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = 700000,
        ).also { setId(it, bookingId) }

        booking.serviceItems.addAll(listOf(
            BookingServiceItem(booking = booking, service = svc1, serviceName = "Стрижка", priceKopecks = 200000, durationMinutes = 60, sortOrder = 0),
            BookingServiceItem(booking = booking, service = svc2, serviceName = "Окрашивание", priceKopecks = 500000, durationMinutes = 120, sortOrder = 1),
        ))

        val data = booking.toNotificationData()

        assertEquals("Стрижка, Окрашивание", data.serviceName)
    }

    @Test
    fun `toNotificationData truncates when more than 3 services`() {
        val master = testMasterProfile()
        val service = testService(serviceId1, "Стрижка", 200000, 60)
        val svc4 = testService(UUID.randomUUID(), "Маникюр", 100000, 30)

        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T14:30:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = 900000,
        ).also { setId(it, bookingId) }

        booking.serviceItems.addAll(listOf(
            BookingServiceItem(booking = booking, service = svc1, serviceName = "Стрижка", priceKopecks = 200000, durationMinutes = 60, sortOrder = 0),
            BookingServiceItem(booking = booking, service = svc2, serviceName = "Окрашивание", priceKopecks = 500000, durationMinutes = 120, sortOrder = 1),
            BookingServiceItem(booking = booking, service = svc3, serviceName = "Укладка", priceKopecks = 100000, durationMinutes = 30, sortOrder = 2),
            BookingServiceItem(booking = booking, service = svc4, serviceName = "Маникюр", priceKopecks = 100000, durationMinutes = 30, sortOrder = 3),
        ))

        val data = booking.toNotificationData()

        assertEquals("Стрижка, Окрашивание +2 ещё", data.serviceName)
    }

    @Test
    fun `toNotificationData single service uses service name`() {
        val master = testMasterProfile()
        val service = testService(serviceId1, "Стрижка", 200000, 60)

        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = 200000,
        ).also { setId(it, bookingId) }

        // No service items → falls back to service.name
        val data = booking.toNotificationData()

        assertEquals("Стрижка", data.serviceName)
    }

    // ── Promo uses aggregate total ─────────────────────────────────────────────

    @Test
    fun `promo applied to total price of all services`() {
        val bundle = ServiceBundleResolver.ServiceBundle(listOf(svc1, svc2), 180 * 60L, 700000,
            listOf(ServiceBundleResolver.ResolvedItem(svc1, 200000, 60, null), ServiceBundleResolver.ResolvedItem(svc2, 500000, 120, null)))
        stubCreateBooking(bundle)
        val promoCode = com.qleex.promo.entity.PromoCode(
            code = "PROMO10",
            type = com.qleex.promo.enums.PromoCodeType.MARKETING,
            discountType = com.qleex.promo.enums.DiscountType.PERCENT,
            discountValue = 10,
        ).also { setId(it, UUID.randomUUID()) }
        whenever(promoCodeService.applyToBooking(eq(clientId), eq("PROMO10"), any(), eq(700000)))
            .thenReturn(com.qleex.promo.ApplyPromoResult(promoCode = promoCode, discountKopecks = 70000))

        val dto = CreateBookingDto(
            masterId = masterId, serviceId = serviceId1,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            additionalServiceIds = listOf(serviceId2),
            promoCode = "PROMO10",
            paymentMode = com.qleex.payments.enums.PaymentMode.FULL_CARD,
        )

        bookingService.createBooking(clientUser, dto)

        // Verify promo was applied with total price (700000), not single service price
        verify(promoCodeService).applyToBooking(eq(clientId), eq("PROMO10"), any(), eq(700000))
    }
}
