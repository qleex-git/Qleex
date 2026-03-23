package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.common.outbox.AftercareEventData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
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
import java.time.*
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class AftercareSchedulerTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var bookingServiceItemRepository: BookingServiceItemRepository
    @Mock lateinit var outboxService: OutboxService
    @Mock lateinit var executor: ScheduledJobExecutor
    @Mock lateinit var suppressionRepository: NotificationCategoryOptOutRepository

    private lateinit var scheduler: AftercareScheduler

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

    // Fixed clock: booking completed 32 min ago
    private val now = LocalDate.of(2026, 3, 22).atTime(14, 0).toInstant(ZoneOffset.UTC)
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private fun masterProfile(): MasterProfile {
        val masterUser = testUser(id = masterUserId, role = Role.MASTER, telegramMasterChatId = 100L)
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = "UTC")
        setId(master, masterProfileId)
        return master
    }

    private fun testBooking(master: MasterProfile, aftercareText: String? = "Увлажняйте волосы"): Booking {
        val clientUser = testUser(id = clientUserId, role = Role.CLIENT, name = "Client", telegramClientChatId = 200L)
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60, aftercareText = aftercareText)
        setId(service, serviceId)
        val completedAt = now.minus(Duration.ofMinutes(32))
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = now.minus(Duration.ofMinutes(120)),
            endsAt = now.minus(Duration.ofMinutes(60)),
            status = BookingStatus.COMPLETED,
            bookingNumber = 42,
            completedAt = completedAt,
        )
        setId(booking, bookingId)
        return booking
    }

    @BeforeEach
    fun setUp() {
        whenever(suppressionRepository.existsByUserIdAndCategory(any(), any())).thenReturn(false)
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = AftercareScheduler(
            bookingRepository, bookingServiceItemRepository, outboxService,
            executor, suppressionRepository, clock,
        )
    }

    @Test
    fun `sendsAftercareAfterCompletion`() {
        val master = masterProfile()
        val booking = testBooking(master)
        whenever(bookingRepository.findNeedingAftercare(any(), any())).thenReturn(listOf(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(emptyList())

        scheduler.sendAftercare()

        val captor = argumentCaptor<DomainEvent>()
        verify(outboxService).publish(captor.capture())
        val event = captor.firstValue as DomainEvent.AftercareSent
        assertEquals("Увлажняйте волосы", event.data.aftercareContent)
        assertEquals("Haircut", event.data.serviceName)
        assertNotNull(booking.aftercareSentAt)
    }

    @Test
    fun `skipsBookingWithNoAftercare`() {
        val master = masterProfile()
        val booking = testBooking(master, aftercareText = null)
        whenever(bookingRepository.findNeedingAftercare(any(), any())).thenReturn(listOf(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(emptyList())

        scheduler.sendAftercare()

        verify(outboxService, never()).publish(any<DomainEvent>())
        assertNotNull(booking.aftercareSentAt)
    }

    @Test
    fun `marksAftercareSentAtAlways`() {
        val master = masterProfile()
        val booking = testBooking(master, aftercareText = null)
        whenever(bookingRepository.findNeedingAftercare(any(), any())).thenReturn(listOf(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(emptyList())

        scheduler.sendAftercare()

        assertNotNull(booking.aftercareSentAt)
    }

    @Test
    fun `combinesMultiServiceAftercare`() {
        val master = masterProfile()
        val booking = testBooking(master, aftercareText = null)
        val service1 = MasterService(master = master, name = "Haircut", priceKopecks = 100000, durationMinutes = 30, aftercareText = "Не мойте голову 24ч")
        setId(service1, UUID.fromString("00000000-0000-0000-0000-000000000021"))
        val service2 = MasterService(master = master, name = "Coloring", priceKopecks = 200000, durationMinutes = 60, aftercareText = "Используйте шампунь для окрашенных")
        setId(service2, UUID.fromString("00000000-0000-0000-0000-000000000022"))

        val item1 = BookingServiceItem(booking = booking, service = service1, serviceName = "Haircut", priceKopecks = 100000, durationMinutes = 30, sortOrder = 0)
        val item2 = BookingServiceItem(booking = booking, service = service2, serviceName = "Coloring", priceKopecks = 200000, durationMinutes = 60, sortOrder = 1)

        whenever(bookingRepository.findNeedingAftercare(any(), any())).thenReturn(listOf(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(listOf(item1, item2))

        scheduler.sendAftercare()

        val captor = argumentCaptor<DomainEvent>()
        verify(outboxService).publish(captor.capture())
        val event = captor.firstValue as DomainEvent.AftercareSent
        assertTrue(event.data.aftercareContent.contains("Haircut"))
        assertTrue(event.data.aftercareContent.contains("Coloring"))
        assertEquals("2 услуг", event.data.serviceName)
    }

    @Test
    fun `respectsSuppression`() {
        val master = masterProfile()
        val booking = testBooking(master)
        whenever(bookingRepository.findNeedingAftercare(any(), any())).thenReturn(listOf(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(emptyList())
        whenever(suppressionRepository.existsByUserIdAndCategory(clientUserId, SuppressionCategory.AFTERCARE_TIPS)).thenReturn(true)

        scheduler.sendAftercare()

        verify(outboxService, never()).publish(any<DomainEvent>())
        assertNotNull(booking.aftercareSentAt) // still marked
    }

    @Test
    fun `idempotent_skipsAlreadySent`() {
        // When findNeedingAftercare returns empty (already sent), nothing happens
        whenever(bookingRepository.findNeedingAftercare(any(), any())).thenReturn(emptyList())

        scheduler.sendAftercare()

        verify(outboxService, never()).publish(any<DomainEvent>())
    }

    @Test
    fun `singleServiceFormat`() {
        val master = masterProfile()
        val booking = testBooking(master, aftercareText = "Простой совет")
        whenever(bookingRepository.findNeedingAftercare(any(), any())).thenReturn(listOf(booking))
        whenever(bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(bookingId)).thenReturn(emptyList())

        scheduler.sendAftercare()

        val captor = argumentCaptor<DomainEvent>()
        verify(outboxService).publish(captor.capture())
        val event = captor.firstValue as DomainEvent.AftercareSent
        assertEquals("Простой совет", event.data.aftercareContent) // plain text, no prefix
        assertFalse(event.data.aftercareContent.contains("\uD83D\uDCCB"))
    }
}
