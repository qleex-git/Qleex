package com.qleex.common.outbox

import com.qleex.bot.dto.BookingNotificationData
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class OutboxServiceTest {

    @Mock lateinit var outboxRepository: OutboxRepository

    @Mock lateinit var objectMapper: ObjectMapper

    private val clock = Clock.fixed(Instant.parse("2026-04-22T12:00:00Z"), ZoneOffset.UTC)
    private lateinit var outboxService: OutboxService

    @BeforeEach
    fun setUp() {
        outboxService = OutboxService(outboxRepository, objectMapper, clock)
    }

    private val sampleData = BookingNotificationData(
        masterChatId = 123L,
        clientChatId = 456L,
        masterId = UUID.randomUUID(),
        clientId = UUID.randomUUID(),
        masterDisplayName = "Master",
        serviceName = "Haircut",
        startsAt = Instant.parse("2025-06-01T10:00:00Z"),
    )

    @Test
    fun `publish wraps DomainEvent in envelope and saves`() {
        val aggregateId = UUID.randomUUID()
        val event = DomainEvent.BookingCreated(aggregateId, sampleData)
        whenever(objectMapper.writeValueAsString(any<EventEnvelope>())).thenReturn("""{"version":1}""")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        outboxService.publish(event)

        verify(objectMapper).writeValueAsString(argThat<EventEnvelope> {
            version == 1 &&
                type == "BOOKING_CREATED" &&
                this.aggregateId == aggregateId
        })
        verify(outboxRepository).save(argThat<OutboxEvent> {
            aggregateType == "BOOKING" &&
                this.aggregateId == aggregateId &&
                eventType == "BOOKING_CREATED" &&
                payload == """{"version":1}""" &&
                processedAt == null
        })
    }

    @Test
    fun `publish handles all event types`() {
        val aggregateId = UUID.randomUUID()
        whenever(objectMapper.writeValueAsString(any<EventEnvelope>())).thenReturn("{}")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        val events = listOf(
            DomainEvent.BookingCreated(aggregateId, sampleData),
            DomainEvent.BookingConfirmed(aggregateId, sampleData),
            DomainEvent.BookingCancelled(aggregateId, sampleData),
            DomainEvent.AutoNoShow(aggregateId, sampleData),
            DomainEvent.Reminder24h(aggregateId, sampleData),
            DomainEvent.Reminder1h(aggregateId, sampleData),
        )

        events.forEach { outboxService.publish(it) }

        verify(outboxRepository, times(6)).save(any<OutboxEvent>())
    }
}
