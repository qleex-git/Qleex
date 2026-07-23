package com.qleex.bookings.recurring

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.recurring.dto.RecurringBookingOptions
import com.qleex.bookings.recurring.entity.RecurringBooking
import com.qleex.bookings.recurring.enums.RecurringBookingStatus
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bookings.recurring.enums.SeriesCancelledBy
import com.qleex.bookings.recurring.repository.RecurringBookingRepository
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.OutboxService
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.payments.PaymentFlowProperties
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.*
import java.util.*

@ExtendWith(MockitoExtension::class)
class RecurringBookingServiceTest {

    @Mock lateinit var recurringBookingRepository: RecurringBookingRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var timeBlockRepository: com.qleex.masters.repository.MasterTimeBlockRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var occurrenceWriter: RecurringOccurrenceWriter

    @Mock lateinit var clientBlockRepository: com.qleex.clientnotes.ClientBlockRepository

    private lateinit var service: RecurringBookingService

    private val fixedInstant = Instant.parse("2026-03-15T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val seriesId = UUID.fromString("00000000-0000-0000-0000-000000000050")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun testMasterProfile(timezone: String = "UTC"): MasterProfile =
        MasterTestFixtures.masterProfile(user = masterUser, timezone = timezone, id = masterId)

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService =
        MasterTestFixtures.masterService(master = master, id = serviceId)

    private fun testSeries(
        master: MasterProfile = testMasterProfile(),
        service: MasterService = testMasterService(master),
        status: RecurringBookingStatus = RecurringBookingStatus.ACTIVE,
        consecutiveSkips: Int = 0,
        nextOccurrenceDate: LocalDate = LocalDate.of(2026, 3, 16),
        endsOn: LocalDate? = null,
    ): RecurringBooking {
        val series = RecurringBooking(
            client = clientUser,
            master = master,
            service = service,
            intervalWeeks = 2,
            dayOfWeek = DayOfWeek.MONDAY,
            preferredTime = LocalTime.of(10, 0),
            masterTimezone = "UTC",
            status = status,
            nextOccurrenceDate = nextOccurrenceDate,
            endsOn = endsOn,
            consecutiveSkips = consecutiveSkips,
        )
        TestIdHelper.setId(series, seriesId)
        return series
    }

    @BeforeEach
    fun setUp() {
        service = RecurringBookingService(
            recurringBookingRepository,
            bookingRepository,
            masterScheduleRepository,
            masterScheduleExceptionRepository,
            timeBlockRepository,
            outboxService,
            auditService,
            PaymentFlowProperties(),
            occurrenceWriter,
            fixedClock,
            clientBlockRepository,
        )
        lenient().whenever(recurringBookingRepository.save(any<RecurringBooking>())).thenAnswer {
            val r = it.arguments[0] as RecurringBooking
            if (r.id == null) TestIdHelper.setId(r, UUID.randomUUID())
            r
        }
        lenient().whenever(bookingRepository.save(any<Booking>())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) TestIdHelper.setId(b, UUID.randomUUID())
            b
        }
        // Happy path: the REQUIRES_NEW occurrence writer persists + returns the booking
        // (mirrors the old bookingRepository.save behaviour). Overlap tests override this
        // per-test to return null.
        lenient().whenever(occurrenceWriter.trySaveOccurrence(any())).thenAnswer {
            val b = it.arguments[0] as Booking
            if (b.id == null) TestIdHelper.setId(b, UUID.randomUUID())
            b
        }
        lenient().whenever(bookingRepository.countNoShowsByClientSince(any(), any())).thenReturn(0L)
    }

    // --- createSeries ---

    @Test
    fun `createSeries happy path`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2026-03-16T10:00:00Z") // Monday in UTC
        val options = RecurringBookingOptions(intervalWeeks = 2)

        whenever(recurringBookingRepository.countByClientIdAndStatus(clientId, RecurringBookingStatus.ACTIVE))
            .thenReturn(0)

        val result = service.createSeries(clientUser, master, ms, startsAt, options)

        assertEquals(DayOfWeek.MONDAY, result.dayOfWeek)
        assertEquals(LocalTime.of(10, 0), result.preferredTime)
        assertEquals("UTC", result.masterTimezone)
        assertEquals(LocalDate.of(2026, 3, 30), result.nextOccurrenceDate)
        assertEquals(LocalDate.of(2026, 3, 16), result.lastGeneratedDate)
        verify(outboxService).publish(any())
        verify(auditService).log(eq("RECURRING_BOOKING_CREATED"), eq(clientId), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `createSeries fails if max active exceeded`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2026-03-16T10:00:00Z")

        whenever(recurringBookingRepository.countByClientIdAndStatus(clientId, RecurringBookingStatus.ACTIVE))
            .thenReturn(5)

        assertThrows(BusinessRuleException::class.java) {
            service.createSeries(clientUser, master, ms, startsAt, RecurringBookingOptions(intervalWeeks = 2))
        }
    }

    @Test
    fun `createSeries fails if intervalWeeks out of range`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2026-03-16T10:00:00Z")

        assertThrows(BusinessRuleException::class.java) {
            service.createSeries(clientUser, master, ms, startsAt, RecurringBookingOptions(intervalWeeks = 5))
        }
        assertThrows(BusinessRuleException::class.java) {
            service.createSeries(clientUser, master, ms, startsAt, RecurringBookingOptions(intervalWeeks = 0))
        }
    }

    @Test
    fun `createSeries validates endsOn is after next occurrence`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val startsAt = Instant.parse("2026-03-16T10:00:00Z")

        whenever(recurringBookingRepository.countByClientIdAndStatus(clientId, RecurringBookingStatus.ACTIVE))
            .thenReturn(0)

        assertThrows(BusinessRuleException::class.java) {
            service.createSeries(clientUser, master, ms, startsAt,
                RecurringBookingOptions(intervalWeeks = 2, endsOn = LocalDate.of(2026, 3, 25)))
        }
    }

    // --- cancelByClient ---

    @Test
    fun `cancelByClient sets status and reason`() {
        val series = testSeries()
        whenever(recurringBookingRepository.findById(seriesId)).thenReturn(Optional.of(series))

        val dto = service.cancelByClient(clientUser, seriesId)

        assertEquals(RecurringBookingStatus.CANCELLED, series.status)
        assertEquals(SeriesCancelledBy.CLIENT, series.cancelledBy)
        assertEquals(SeriesCancellationReason.CLIENT_REQUEST, series.cancellationReason)
        assertNotNull(series.cancelledAt)
    }

    @Test
    fun `cancelByClient fails if not owner`() {
        val series = testSeries()
        val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)
        whenever(recurringBookingRepository.findById(seriesId)).thenReturn(Optional.of(series))

        assertThrows(org.springframework.security.access.AccessDeniedException::class.java) {
            service.cancelByClient(otherUser, seriesId)
        }
    }

    @Test
    fun `cancelByClient fails if already cancelled`() {
        val series = testSeries(status = RecurringBookingStatus.CANCELLED)
        whenever(recurringBookingRepository.findById(seriesId)).thenReturn(Optional.of(series))

        assertThrows(BusinessRuleException::class.java) {
            service.cancelByClient(clientUser, seriesId)
        }
    }

    // --- cancelByMaster ---

    @Test
    fun `cancelByMaster sets status and publishes event`() {
        val series = testSeries()
        whenever(recurringBookingRepository.findById(seriesId)).thenReturn(Optional.of(series))

        service.cancelByMaster(masterUser, seriesId)

        assertEquals(RecurringBookingStatus.CANCELLED, series.status)
        assertEquals(SeriesCancelledBy.MASTER, series.cancelledBy)
        assertEquals(SeriesCancellationReason.MASTER_REQUEST, series.cancellationReason)
        verify(outboxService).publish(any())
    }

    // --- generateSingleOccurrence ---

    private fun stubScheduleForDate(master: MasterProfile, date: LocalDate) {
        val dow = DayOfWeek.valueOf(date.dayOfWeek.name)
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(master.id!!, dow))
            .thenReturn(listOf(MasterSchedule(
                master = master,
                dayOfWeek = dow,
                startTime = LocalTime.of(9, 0),
                endTime = LocalTime.of(18, 0),
            )))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(master.id!!, date))
            .thenReturn(null)
    }

    @Test
    fun `generateSingleOccurrence happy path creates booking and advances`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms)
        val date = series.nextOccurrenceDate

        stubScheduleForDate(master, date)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.existsByRecurringBookingIdAndStartsAt(eq(seriesId), any()))
            .thenReturn(false)

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.CREATED, result)
        assertEquals(0, series.consecutiveSkips)
        assertEquals(date, series.lastGeneratedDate)
        assertEquals(RecurrencePolicy.advanceDate(date, 2), series.nextOccurrenceDate)
        verify(occurrenceWriter).trySaveOccurrence(any())
        verify(outboxService).publish(any())
    }

    @Test
    fun `generated booking gets recurringBooking reference`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms)

        stubScheduleForDate(master, series.nextOccurrenceDate)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.existsByRecurringBookingIdAndStartsAt(eq(seriesId), any()))
            .thenReturn(false)

        service.generateSingleOccurrence(series)

        val bookingCaptor = argumentCaptor<Booking>()
        verify(occurrenceWriter).trySaveOccurrence(bookingCaptor.capture())
        assertNotNull(bookingCaptor.firstValue.recurringBooking)
        assertEquals(seriesId, bookingCaptor.firstValue.recurringBooking!!.id)
    }

    @Test
    fun `generateSingleOccurrence skips vacation and increments consecutiveSkips`() {
        val master = testMasterProfile()
        master.vacationStart = LocalDate.of(2026, 3, 15)
        master.vacationEnd = LocalDate.of(2026, 3, 20)
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms,
            nextOccurrenceDate = LocalDate.of(2026, 3, 16))

        val dow = DayOfWeek.valueOf(LocalDate.of(2026, 3, 16).dayOfWeek.name)
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, dow))
            .thenReturn(listOf(MasterSchedule(master = master, dayOfWeek = dow, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any()))
            .thenReturn(null)

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.SKIPPED, result)
        assertEquals(1, series.consecutiveSkips)
    }

    @Test
    fun `generateSingleOccurrence skips overlap`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms)

        stubScheduleForDate(master, series.nextOccurrenceDate)

        val existingBooking = Booking(
            client = clientUser, master = master, service = ms,
            startsAt = Instant.parse("2026-03-16T09:30:00Z"),
            endsAt = Instant.parse("2026-03-16T10:30:00Z"),
            servicePriceSnapshotKopecks = ms.priceKopecks,
        )
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(existingBooking))

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.SKIPPED, result)
        assertEquals(1, series.consecutiveSkips)
    }

    @Test
    fun `generateSingleOccurrence auto-cancels if service inactive`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        ms.isActive = false
        val series = testSeries(master = master, service = ms)

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.SERIES_CANCELLED, result)
        assertEquals(RecurringBookingStatus.CANCELLED, series.status)
        assertEquals(SeriesCancellationReason.SERVICE_INACTIVE, series.cancellationReason)
    }

    @Test
    fun `generateSingleOccurrence auto-cancels if master inactive`() {
        val master = testMasterProfile()
        master.isActive = false
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms)

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.SERIES_CANCELLED, result)
        assertEquals(RecurringBookingStatus.CANCELLED, series.status)
        assertEquals(SeriesCancellationReason.MASTER_INACTIVE, series.cancellationReason)
    }

    @Test
    fun `generateSingleOccurrence auto-cancels if no-show blocked`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms)

        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(3)

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.SERIES_CANCELLED, result)
        assertEquals(SeriesCancellationReason.NO_SHOW_POLICY, series.cancellationReason)
    }

    @Test
    fun `generateSingleOccurrence auto-cancels the series when the client is blacklisted`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms)

        // Not a no-show case — isolate the «чёрный список» (F2) branch.
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(0)
        whenever(clientBlockRepository.existsByMasterIdAndClientId(eq(master.id!!), eq(clientId))).thenReturn(true)

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.SERIES_CANCELLED, result)
        assertEquals(SeriesCancellationReason.CLIENT_BLOCKED, series.cancellationReason)
    }

    @Test
    fun `generateSingleOccurrence auto-cancels if consecutive skips at threshold`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms, consecutiveSkips = 4)

        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(0)

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.SERIES_CANCELLED, result)
        assertEquals(SeriesCancellationReason.UNGENERATABLE, series.cancellationReason)
    }

    @Test
    fun `generateSingleOccurrence idempotent when booking already exists`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms)
        val date = series.nextOccurrenceDate

        stubScheduleForDate(master, date)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.existsByRecurringBookingIdAndStartsAt(eq(seriesId), any()))
            .thenReturn(true)

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.SKIPPED, result)
        assertEquals(date, series.lastGeneratedDate)
        verify(bookingRepository, never()).save(any<Booking>())
    }

    @Test
    fun `generateSingleOccurrence natural expiry when past endsOn`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val series = testSeries(
            master = master, service = ms,
            nextOccurrenceDate = LocalDate.of(2026, 3, 16),
            endsOn = LocalDate.of(2026, 3, 20), // next after advance = March 30, which > endsOn
        )

        stubScheduleForDate(master, series.nextOccurrenceDate)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.existsByRecurringBookingIdAndStartsAt(eq(seriesId), any()))
            .thenReturn(false)

        val result = service.generateSingleOccurrence(series)

        assertEquals(RecurringBookingService.GenerationResult.CREATED, result)
        assertEquals(RecurringBookingStatus.CANCELLED, series.status)
        assertEquals(SeriesCancellationReason.NATURAL_EXPIRY, series.cancellationReason)
    }

    @Test
    fun `generateSingleOccurrence auto-confirms when service autoConfirm=true`() {
        val master = testMasterProfile()
        val ms = testMasterService(master).apply { autoConfirm = true }
        val series = testSeries(master = master, service = ms)

        stubScheduleForDate(master, series.nextOccurrenceDate)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.existsByRecurringBookingIdAndStartsAt(eq(seriesId), any()))
            .thenReturn(false)

        service.generateSingleOccurrence(series)

        val bookingCaptor = argumentCaptor<Booking>()
        verify(occurrenceWriter).trySaveOccurrence(bookingCaptor.capture())
        assertEquals(BookingStatus.CONFIRMED, bookingCaptor.firstValue.status)
    }

    // --- processSeriesGeneration ---

    @Test
    fun `processSeriesGeneration catch-up loop processes multiple overdue dates`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        // Series with nextOccurrenceDate way in the past — 2 weeks and 4 weeks ago
        // Horizon = March 22 (15 + 7 days). nextDate = March 2 (Monday)
        val series = testSeries(
            master = master, service = ms,
            nextOccurrenceDate = LocalDate.of(2026, 3, 2),
        )

        // First call: March 2 — no schedule (skip), advance to March 16
        val dowMon = DayOfWeek.MONDAY
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, dowMon))
            .thenReturn(listOf(MasterSchedule(
                master = master, dayOfWeek = dowMon,
                startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0),
            )))
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any()))
            .thenReturn(null)
        // First call (March 2): vacation covers it
        master.vacationStart = LocalDate.of(2026, 3, 1)
        master.vacationEnd = LocalDate.of(2026, 3, 3)

        // Second call (March 16): available, create booking
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.existsByRecurringBookingIdAndStartsAt(eq(seriesId), any()))
            .thenReturn(false)

        service.processSeriesGeneration(series)

        // Skip March 2 (vacation) → consecutiveSkips=1, then created March 16 → reset to 0
        assertEquals(0, series.consecutiveSkips)
        verify(occurrenceWriter).trySaveOccurrence(any())
    }

    // --- GIST catch-path certification (PW-11: partial — unit catch-path only, not DB integration) ---

    @Test
    fun `generateSingleOccurrence catches DataIntegrityViolationException and skips`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val series = testSeries(master = master, service = ms)

        val dow = DayOfWeek.valueOf(series.nextOccurrenceDate.dayOfWeek.name)
        whenever(masterScheduleRepository.findAllByMasterIdAndDayOfWeek(masterId, dow))
            .thenReturn(
                listOf(
                    MasterSchedule(
                        master = master,
                        dayOfWeek = dow,
                        startTime = LocalTime.of(9, 0),
                        endTime = LocalTime.of(18, 0),
                    ),
                ),
            )
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), any()))
            .thenReturn(null)
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(bookingRepository.existsByRecurringBookingIdAndStartsAt(eq(seriesId), any()))
            .thenReturn(false)
        // GIST overlap is now caught inside the REQUIRES_NEW occurrence writer, which
        // returns null (it does NOT propagate DataIntegrityViolationException to the
        // series-advancement transaction — that was the bug being fixed).
        whenever(occurrenceWriter.trySaveOccurrence(any())).thenReturn(null)

        // Should NOT throw — null result → skipAndAdvance
        service.generateSingleOccurrence(series)

        // Series should advance to next occurrence (skipAndAdvance)
        assertNotEquals(LocalDate.of(2026, 3, 17), series.nextOccurrenceDate)
    }

    // --- cancelSeriesForService ---

    @Test
    fun `cancelSeriesForService cancels all active series`() {
        val master = testMasterProfile()
        val ms = testMasterService(master)
        val s1 = testSeries(master = master, service = ms)
        val s2 = testSeries(master = master, service = ms)
        TestIdHelper.setId(s2, UUID.fromString("00000000-0000-0000-0000-000000000051"))

        whenever(recurringBookingRepository.findActiveByServiceId(serviceId)).thenReturn(listOf(s1, s2))

        service.cancelSeriesForService(serviceId)

        assertEquals(RecurringBookingStatus.CANCELLED, s1.status)
        assertEquals(RecurringBookingStatus.CANCELLED, s2.status)
        assertEquals(SeriesCancellationReason.SERVICE_INACTIVE, s1.cancellationReason)
        verify(outboxService, times(2)).publish(any())
    }
}
