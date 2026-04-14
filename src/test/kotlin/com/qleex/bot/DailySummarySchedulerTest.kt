package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.*
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class DailySummarySchedulerTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var executor: ScheduledJobExecutor

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var valueOps: ValueOperations<String, String>

    @Mock lateinit var suppressionRepository: NotificationCategoryOptOutRepository

    private lateinit var scheduler: DailySummaryScheduler

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterProfileId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val clientUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun masterProfile(timezone: String = "UTC"): MasterProfile {
        val masterUser = testUser(id = masterUserId, role = Role.MASTER, telegramMasterChatId = 100L)
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = timezone)
        setId(master, masterProfileId)
        return master
    }

    private fun testBooking(master: MasterProfile, startsAt: Instant): Booking {
        val clientUser = testUser(id = clientUserId, role = Role.CLIENT, name = "Client Name")
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, serviceId)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = startsAt,
            endsAt = startsAt.plusSeconds(3600),
            status = BookingStatus.CONFIRMED,
            bookingNumber = 42,
        )
        setId(booking, bookingId)
        return booking
    }

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any<String>(), any<String>(), any<Duration>())).thenReturn(true)
        whenever(suppressionRepository.existsByUserIdAndCategory(any(), any())).thenReturn(false)
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
    }

    private fun buildScheduler(clock: Clock): DailySummaryScheduler {
        scheduler = DailySummaryScheduler(
            masterProfileRepository, bookingRepository, outboxService,
            executor, redisTemplate, suppressionRepository, clock,
        )
        return scheduler
    }

    @Test
    fun `sendsSummaryAtSevenAM`() {
        // Clock at 07:02 UTC
        val clock = Clock.fixed(
            LocalDate.of(2026, 3, 22).atTime(7, 2).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))

        val bookingStart = LocalDate.of(2026, 3, 22).atTime(10, 0).toInstant(ZoneOffset.UTC)
        val booking = testBooking(master, bookingStart)
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterProfileId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(booking))

        scheduler.sendDailySummaries()

        val captor = argumentCaptor<DomainEvent>()
        verify(outboxService).publish(captor.capture())
        val event = captor.firstValue
        assertTrue(event is DomainEvent.DailySummary)
        val summary = event as DomainEvent.DailySummary
        assertEquals(1, summary.data.bookingCount)
        assertEquals("Master", summary.data.masterName)
    }

    @Test
    fun `skipsMasterOutsideSendWindow`() {
        // Clock at 08:00 UTC — outside 07:00-07:04 window
        val clock = Clock.fixed(
            LocalDate.of(2026, 3, 22).atTime(8, 0).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))

        scheduler.sendDailySummaries()

        verify(outboxService, never()).publish(any<DomainEvent>())
    }

    @Test
    fun `skipsWhenNoBookings`() {
        val clock = Clock.fixed(
            LocalDate.of(2026, 3, 22).atTime(7, 2).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterProfileId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())

        scheduler.sendDailySummaries()

        verify(outboxService, never()).publish(any<DomainEvent>())
    }

    @Test
    fun `skipsWhenSuppressed`() {
        val clock = Clock.fixed(
            LocalDate.of(2026, 3, 22).atTime(7, 2).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))
        whenever(suppressionRepository.existsByUserIdAndCategory(masterUserId, SuppressionCategory.DAILY_SUMMARY))
            .thenReturn(true)

        scheduler.sendDailySummaries()

        verify(outboxService, never()).publish(any<DomainEvent>())
    }

    @Test
    fun `idempotent_skipsDuplicate`() {
        val clock = Clock.fixed(
            LocalDate.of(2026, 3, 22).atTime(7, 2).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))
        // Redis key already set
        whenever(valueOps.setIfAbsent(any<String>(), any<String>(), any<Duration>())).thenReturn(false)

        scheduler.sendDailySummaries()

        verify(outboxService, never()).publish(any<DomainEvent>())
    }

    @Test
    fun `includesBookingNumbersInEvent`() {
        val clock = Clock.fixed(
            LocalDate.of(2026, 3, 22).atTime(7, 2).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))

        val bookingStart = LocalDate.of(2026, 3, 22).atTime(10, 0).toInstant(ZoneOffset.UTC)
        val booking = testBooking(master, bookingStart)
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterProfileId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(booking))

        scheduler.sendDailySummaries()

        val captor = argumentCaptor<DomainEvent>()
        verify(outboxService).publish(captor.capture())
        val summary = (captor.firstValue as DomainEvent.DailySummary).data
        assertEquals("Q-00042", summary.bookings.first().bookingNumber)
    }

    @Test
    fun `structuredFirstBookingStartsAt`() {
        val clock = Clock.fixed(
            LocalDate.of(2026, 3, 22).atTime(7, 2).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))

        val bookingStart = LocalDate.of(2026, 3, 22).atTime(10, 0).toInstant(ZoneOffset.UTC)
        val booking = testBooking(master, bookingStart)
        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(masterProfileId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(booking))

        scheduler.sendDailySummaries()

        val captor = argumentCaptor<DomainEvent>()
        verify(outboxService).publish(captor.capture())
        val summary = (captor.firstValue as DomainEvent.DailySummary).data
        assertNotNull(summary.firstBookingStartsAt)
        assertEquals(bookingStart, summary.firstBookingStartsAt)
    }

    @Test
    fun `multiTimezone_sendsOnlyMatchingMasters`() {
        // Clock at 07:02 UTC
        val clock = Clock.fixed(
            LocalDate.of(2026, 3, 22).atTime(7, 2).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        // Master 1: UTC — local time 07:02, within window
        val master1User = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000011"), role = Role.MASTER, telegramMasterChatId = 101L)
        val master1 = MasterProfile(user = master1User, displayName = "Master UTC", city = "London", timezone = "UTC")
        val master1Id = UUID.fromString("00000000-0000-0000-0000-000000000012")
        setId(master1, master1Id)

        // Master 2: Asia/Tokyo (UTC+9) — local time 16:02, outside window
        val master2User = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000021"), role = Role.MASTER, telegramMasterChatId = 102L)
        val master2 = MasterProfile(user = master2User, displayName = "Master Tokyo", city = "Tokyo", timezone = "Asia/Tokyo")
        val master2Id = UUID.fromString("00000000-0000-0000-0000-000000000022")
        setId(master2, master2Id)

        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master1, master2)))

        val bookingStart = LocalDate.of(2026, 3, 22).atTime(10, 0).toInstant(ZoneOffset.UTC)
        val clientUser = testUser(id = clientUserId, role = Role.CLIENT, name = "Client")
        val service1 = MasterService(master = master1, name = "Cut", priceKopecks = 100000, durationMinutes = 30)
        setId(service1, UUID.fromString("00000000-0000-0000-0000-000000000030"))
        val booking1 = Booking(
            client = clientUser, master = master1, service = service1,
            startsAt = bookingStart, endsAt = bookingStart.plusSeconds(1800),
            status = BookingStatus.CONFIRMED, bookingNumber = 1,
        )
        setId(booking1, UUID.fromString("00000000-0000-0000-0000-000000000050"))

        whenever(bookingRepository.findNonCancelledForMasterOnDay(eq(master1Id), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(listOf(booking1))

        scheduler.sendDailySummaries()

        // Only master1 should receive a summary
        val captor = argumentCaptor<DomainEvent>()
        verify(outboxService, times(1)).publish(captor.capture())
        val summary = (captor.firstValue as DomainEvent.DailySummary).data
        assertEquals("Master UTC", summary.masterName)

        // Master2 bookings should never be queried (outside window)
        verify(bookingRepository, never()).findNonCancelledForMasterOnDay(eq(master2Id), any(), any(), any())
    }
}
