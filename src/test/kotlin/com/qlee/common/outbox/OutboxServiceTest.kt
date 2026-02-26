package com.qlee.common.outbox

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class OutboxServiceTest {

    @Mock lateinit var outboxRepository: OutboxRepository
    @Mock lateinit var objectMapper: ObjectMapper

    @InjectMocks lateinit var outboxService: OutboxService

    @Test
    fun `publish saves outbox event with serialized payload`() {
        val aggregateId = UUID.randomUUID()
        val payload = mapOf("key" to "value")
        whenever(objectMapper.writeValueAsString(payload)).thenReturn("""{"key":"value"}""")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        outboxService.publish("BOOKING", aggregateId, "BOOKING_CREATED", payload)

        verify(objectMapper).writeValueAsString(payload)
        verify(outboxRepository).save(argThat<OutboxEvent> {
            aggregateType == "BOOKING" &&
                this.aggregateId == aggregateId &&
                eventType == "BOOKING_CREATED" &&
                this.payload == """{"key":"value"}""" &&
                processedAt == null
        })
    }
}
