package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.payments.InitiateDepositResult
import com.qleex.payments.PaymentCreationService
import com.qleex.payments.PaymentFlowProperties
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
class BookingServiceScheduleExceptionTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var paymentService: PaymentService

    @Mock lateinit var paymentCreationService: PaymentCreationService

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

    @Mock private lateinit var recurringBreakExpander: com.qleex.masters.RecurringBreakExpander

    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository

    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository

    @Mock lateinit var bookingIntentService: com.qleex.bookings.intent.BookingIntentService

    private lateinit var slotEngine: SlotEngine
    private lateinit var slotAvailabilityService: SlotAvailabilityService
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

    private fun testMasterProfile(
        timezone: String = "UTC",
        bufferMinutes: Int = 0,
        vacationStart: LocalDate? = null,
        vacationEnd: LocalDate? = null,
    ): MasterProfile {
        val profile = MasterProfile(
            user = masterUser, displayName = "Master", city = "Moscow",
            timezone = timezone, bufferMinutes = bufferMinutes,
            vacationStart = vacationStart, vacationEnd = vacationEnd,
        )
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile(), duration: Int = 60): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = duration)
        setId(ms, serviceId)
        return ms
    }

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
        val pfp = PaymentFlowProperties(enabled = true)
        val pff = com.qleex.payments.PaymentsFeatureFlag(pfp)
        bookingService = BookingService(
            bookingRepository, masterProfileRepository, masterServiceRepository,
            outboxService, paymentCreationService, promoCodeService,
            recurringBookingService, serviceBundleResolver,
            waitlistService, bookingFundingResolver,
            giftCardService, giftCardUsageRepository, packageService,
            paymentFlowProperties = pfp, paymentsFlag = pff, slotAvailabilityService, bookingIntentService,
            BookingReadEnrichmentService(reviewRepository, clientNoteRepository, clientTagAssignmentRepository, clientCrmAssembler, chatService, chatPolicy, userAuthIdentityRepository, intakeFormRepository, intakeResponseRepository, bookingRepository, fixedClock),
            salonMasterRepository = mock(),
            emailVerificationGuard = mock(),
            meterRegistry, fixedClock,
        )
        lenient().whenever(bookingFundingResolver.resolve(any(), anyOrNull(), anyOrNull(), any(), any(), any(), any()))
            .thenReturn(BookingFunding.StandardPayment(200_000))
        lenient().whenever(paymentCreationService.initiateDeposit(any(), any())).thenReturn(InitiateDepositResult(UUID.randomUUID(), null))
        lenient().whenever(chatService.getUnreadCountForBookings(any(), any())).thenReturn(emptyMap())
        lenient().whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
        lenient().whenever(reviewRepository.countByMasterId(any())).thenReturn(0L)
        lenient().whenever(serviceBundleResolver.resolveForSlots(any(), any(), anyOrNull())).thenAnswer {
            val ms = testMasterService(testMasterProfile())
            val item = ServiceBundleResolver.ResolvedItem(ms, ms.priceKopecks, ms.durationMinutes, null)
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks, listOf(item))
        }
        lenient().whenever(serviceBundleResolver.resolve(any(), anyOrNull(), any(), anyOrNull(), anyOrNull())).thenAnswer {
            val ms = testMasterService(testMasterProfile())
            val item = ServiceBundleResolver.ResolvedItem(ms, ms.priceKopecks, ms.durationMinutes, null)
            ServiceBundleResolver.ServiceBundle(listOf(ms), ms.durationMinutes * 60L, ms.priceKopecks, listOf(item))
        }
        lenient().whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(any())).thenReturn(emptyList())
        lenient().whenever(bookingServiceItemRepository.findAllByBookingIdInOrderBySortOrder(any())).thenReturn(emptyList())
    }

    // ── Buffer tests ────────────────────────────────────────────────────────

    @Test
    fun `buffer respects after-booking gap`() {
        val master = testMasterProfile(bufferMinutes = 15)
        val ms = testMasterService(master, duration = 60)
        val date = LocalDate.of(2025, 6, 2) // Monday

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(13, 0))))
        // Existing booking 10:00-11:00
        val existing = Booking(
            client = clientUser, master = master, service = ms,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        ).also { setId(it, UUID.randomUUID()) }
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(existing))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        // Booking ends 11:00 + 15 min buffer = 11:15. First valid start: 11:15.
        // With 15 min step: 11:15, 11:30, 11:45, 12:00 = 4 slots
        assertTrue(slots.isNotEmpty())
        assertEquals(Instant.parse("2025-06-02T11:15:00Z"), slots[0].startsAt)
    }

    @Test
    fun `buffer 0 allows adjacent booking`() {
        val master = testMasterProfile(bufferMinutes = 0)
        val ms = testMasterService(master, duration = 60)
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(13, 0))))
        val existing = Booking(
            client = clientUser, master = master, service = ms,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        ).also { setId(it, UUID.randomUUID()) }
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(existing))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        // buffer=0: first slot right after booking at 11:00
        assertEquals(Instant.parse("2025-06-02T11:00:00Z"), slots[0].startsAt)
    }

    @Test
    fun `buffer 15 blocks candidate at exact boundary`() {
        val master = testMasterProfile(bufferMinutes = 15)
        val ms = testMasterService(master, duration = 60)
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(14, 0))))
        val existing = Booking(
            client = clientUser, master = master, service = ms,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        ).also { setId(it, UUID.randomUUID()) }
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(existing))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        // Booking ends 11:00 + buffer 15 min = 11:15.
        // 11:00 candidate blocked (11:00 < 11:15), 11:15 allowed (11:15 == 11:15 → not >)
        val slotStarts = slots.map { it.startsAt }
        assertFalse(slotStarts.contains(Instant.parse("2025-06-02T11:00:00Z")))
        assertTrue(slotStarts.contains(Instant.parse("2025-06-02T11:15:00Z")))
    }

    @Test
    fun `15-min stepping finds intermediate slots`() {
        val master = testMasterProfile(bufferMinutes = 15)
        val ms = testMasterService(master, duration = 60)
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(14, 0))))
        // Booking ends 11:00, buffer 15 = blocked until 11:15
        val existing = Booking(
            client = clientUser, master = master, service = ms,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        ).also { setId(it, UUID.randomUUID()) }
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(existing))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        // 11:15 is found thanks to 15-min step (would be missed with 60-min step)
        assertTrue(slots.any { it.startsAt == Instant.parse("2025-06-02T11:15:00Z") })
    }

    // ── Vacation tests ──────────────────────────────────────────────────────

    @Test
    fun `vacation date returns empty slots`() {
        val master = testMasterProfile(vacationStart = LocalDate.of(2025, 6, 1), vacationEnd = LocalDate.of(2025, 6, 10))
        val ms = testMasterService(master)
        val date = LocalDate.of(2025, 6, 5)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.THURSDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        assertTrue(slots.isEmpty())
    }

    // ── DAY_OFF tests ───────────────────────────────────────────────────────

    @Test
    fun `DAY_OFF exception returns empty slots`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(masterId, date))
            .thenReturn(MasterScheduleException(master = master, exceptionDate = date, type = ScheduleExceptionType.DAY_OFF))

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        assertTrue(slots.isEmpty())
    }

    // ── CUSTOM_HOURS tests ──────────────────────────────────────────────────

    @Test
    fun `CUSTOM_HOURS generates slots from custom window`() {
        val master = testMasterProfile()
        val ms = testMasterService(master, duration = 60)
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        // Weekly: 9-18, but custom hours: 14-17
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(masterId, date))
            .thenReturn(MasterScheduleException(
                master = master, exceptionDate = date, type = ScheduleExceptionType.CUSTOM_HOURS,
                startTime = LocalTime.of(14, 0), endTime = LocalTime.of(17, 0),
            ))
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        // 14:00-17:00, 60 min, 15 min step = 9 slots (14:00..16:00)
        assertEquals(9, slots.size)
        assertEquals(Instant.parse("2025-06-02T14:00:00Z"), slots[0].startsAt)
        assertEquals(Instant.parse("2025-06-02T16:00:00Z"), slots[8].startsAt)
    }

    @Test
    fun `exception on different date is ignored`() {
        val master = testMasterProfile()
        val ms = testMasterService(master, duration = 60)
        val date = LocalDate.of(2025, 6, 2)

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterId(masterId))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(10, 0), endTime = LocalTime.of(12, 0))))
        // No exception on this specific date
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(masterId, date)).thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        val slots = slotAvailabilityService.getAvailableSlots(masterId, date, listOf(serviceId))

        // Falls through to weekly: 10:00-12:00, 60 min, 15 min step = 5 slots
        assertEquals(5, slots.size)
    }

    // ── createBooking validation ────────────────────────────────────────────

    @Test
    fun `createBooking rejects vacation date`() {
        val master = testMasterProfile(vacationStart = LocalDate.of(2025, 6, 2), vacationEnd = LocalDate.of(2025, 6, 5))
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
        assertTrue(ex.message!!.contains("отпуске"))
    }

    @Test
    fun `createBooking rejects DAY_OFF`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")
        val date = LocalDate.of(2025, 6, 2)

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(masterId, date))
            .thenReturn(MasterScheduleException(master = master, exceptionDate = date, type = ScheduleExceptionType.DAY_OFF))

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
        assertTrue(ex.message!!.contains("выходной"))
    }

    @Test
    fun `createBooking validates CUSTOM_HOURS window`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        // Request at 10:00, but custom hours only 14:00-17:00
        val startsAt = Instant.parse("2025-06-02T10:00:00Z")
        val date = LocalDate.of(2025, 6, 2)

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(emptyList())
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(masterId, date))
            .thenReturn(MasterScheduleException(
                master = master, exceptionDate = date, type = ScheduleExceptionType.CUSTOM_HOURS,
                startTime = LocalTime.of(14, 0), endTime = LocalTime.of(17, 0),
            ))

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
        assertTrue(ex.message!!.contains("вне рабочих часов"))
    }

    @Test
    fun `checkNoOverlap applies buffer`() {
        val master = testMasterProfile(bufferMinutes = 30)
        val ms = testMasterService(master)
        // Existing booking 10:00-11:00 + 30 min buffer → blocks until 11:30
        // New booking at 11:15 should be rejected
        val startsAt = Instant.parse("2025-06-02T11:15:00Z")

        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(0L)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, DayOfWeek.MONDAY))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any())).thenReturn(null)
        val existing = Booking(
            client = clientUser, master = master, service = ms,
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
            endsAt = Instant.parse("2025-06-02T11:00:00Z"),
        ).also { setId(it, UUID.randomUUID()) }
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(existing))

        val ex = assertThrows(BusinessRuleException::class.java) {
            bookingService.createBooking(clientUser, CreateBookingDto(masterId, serviceId, startsAt))
        }
        assertTrue(ex.message!!.contains("уже занят"))
    }
}
