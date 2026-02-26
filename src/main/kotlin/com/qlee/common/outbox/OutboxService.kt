package com.qlee.common.outbox

import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Service
class OutboxService(
    private val outboxRepository: OutboxRepository,
    private val objectMapper: ObjectMapper,
) {
    fun publish(aggregateType: String, aggregateId: UUID, eventType: String, payload: Any) {
        val json = objectMapper.writeValueAsString(payload)
        outboxRepository.save(
            OutboxEvent(
                aggregateType = aggregateType,
                aggregateId = aggregateId,
                eventType = eventType,
                payload = json,
            )
        )
    }
}
