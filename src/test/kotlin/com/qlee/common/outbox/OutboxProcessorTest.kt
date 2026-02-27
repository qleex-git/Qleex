package com.qlee.common.outbox

import com.qlee.bot.NotificationService
import com.qlee.bot.dto.BookingNotificationData
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class OutboxProcessorTest {

    @Mock lateinit var outboxRepository: OutboxRepository
    @Mock lateinit var notificationService: NotificationService
    @Mock lateinit var objectMapper: ObjectMapper

    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var outboxProcessor: OutboxProcessor

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        outboxProcessor = OutboxProcessor(outboxRepository, notificationService, objectMapper, meterRegistry)
    }

    private fun testEvent(eventType: String, id: UUID = UUID.randomUUID()): OutboxEvent {
        val event = OutboxEvent(
            aggregateType = "BOOKING",
            aggregateId = UUID.randomUUID(),
            eventType = eventType,
            payload = "{}",
        )
        val field = OutboxEvent::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(event, id)
        return event
    }

    private val sampleData = BookingNotificationData(
        masterChatId = 123L,
        clientChatId = 456L,
        masterDisplayName = "Master",
        serviceName = "Haircut",
        startsAt = Instant.parse("2025-06-01T10:00:00Z"),
    )

    @Test
    fun `processEvents does nothing when no unprocessed events`() {
        whenever(outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()).thenReturn(emptyList())

        outboxProcessor.processEvents()

        verifyNoInteractions(notificationService)
    }

    @Test
    fun `processEvents dispatches BOOKING_CREATED and marks processed`() {
        val event = testEvent("BOOKING_CREATED")
        whenever(outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()).thenReturn(listOf(event))
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        outboxProcessor.processEvents()

        verify(notificationService).notifyMasterNewBooking(sampleData)
        assertNotNull(event.processedAt)
        verify(outboxRepository).save(event)
        assertEquals(1.0, meterRegistry.counter("outbox.processed").count())
    }

    @Test
    fun `processEvents dispatches BOOKING_CONFIRMED`() {
        val event = testEvent("BOOKING_CONFIRMED")
        whenever(outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()).thenReturn(listOf(event))
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        outboxProcessor.processEvents()

        verify(notificationService).notifyClientBookingConfirmed(sampleData)
        assertNotNull(event.processedAt)
    }

    @Test
    fun `processEvents dispatches BOOKING_CANCELLED`() {
        val event = testEvent("BOOKING_CANCELLED")
        whenever(outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()).thenReturn(listOf(event))
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        outboxProcessor.processEvents()

        verify(notificationService).notifyBookingCancelled(sampleData)
    }

    @Test
    fun `processEvents dispatches AUTO_NO_SHOW`() {
        val event = testEvent("AUTO_NO_SHOW")
        whenever(outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()).thenReturn(listOf(event))
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        outboxProcessor.processEvents()

        verify(notificationService).notifyAutoNoShow(sampleData)
    }

    @Test
    fun `processEvents dispatches REMINDER_24H`() {
        val event = testEvent("REMINDER_24H")
        whenever(outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()).thenReturn(listOf(event))
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        outboxProcessor.processEvents()

        verify(notificationService).notifyReminder(sampleData, 24)
    }

    @Test
    fun `processEvents dispatches REMINDER_1H`() {
        val event = testEvent("REMINDER_1H")
        whenever(outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()).thenReturn(listOf(event))
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        outboxProcessor.processEvents()

        verify(notificationService).notifyReminder(sampleData, 1)
    }

    @Test
    fun `processEvents continues processing after failure on one event`() {
        val event1 = testEvent("BOOKING_CREATED")
        val event2 = testEvent("BOOKING_CONFIRMED")
        whenever(outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()).thenReturn(listOf(event1, event2))
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)
        // First event throws, second succeeds
        doThrow(RuntimeException("Telegram error")).whenever(notificationService).notifyMasterNewBooking(any())
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        outboxProcessor.processEvents()

        assertNull(event1.processedAt)
        assertNotNull(event2.processedAt)
        verify(notificationService).notifyMasterNewBooking(sampleData)
        verify(notificationService).notifyClientBookingConfirmed(sampleData)
        assertEquals(1.0, meterRegistry.counter("outbox.failed").count())
        assertEquals(1.0, meterRegistry.counter("outbox.processed").count())
    }
}
