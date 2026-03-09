package com.qleex.common.outbox

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Instant

@Component
class OutboxProcessor(
    private val outboxRepository: OutboxRepository,
    handlers: List<DomainEventHandler>,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(OutboxProcessor::class.java)

    private val handlerIndex: Map<DomainEventType, List<DomainEventHandler>> =
        handlers.flatMap { handler ->
            handler.supportedTypes().map { type -> type to handler }
        }.groupBy({ it.first }, { it.second })

    @Scheduled(fixedDelayString = "\${app.scheduling.outbox-delay:5000}")
    @Transactional
    fun processEvents() {
        val events = outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()
        if (events.isEmpty()) return

        log.debug("Processing {} outbox events", events.size)
        for (event in events) {
            try {
                val eventType = try {
                    DomainEventType.valueOf(event.eventType)
                } catch (_: IllegalArgumentException) {
                    log.warn("Unknown event type: {}", event.eventType)
                    event.processedAt = Instant.now()
                    outboxRepository.save(event)
                    meterRegistry.counter("outbox.skipped").increment()
                    continue
                }

                val dataPayload = extractDataPayload(event.payload)

                val eventHandlers = handlerIndex[eventType]
                if (eventHandlers.isNullOrEmpty()) {
                    log.warn("No handlers registered for event type: {}", eventType)
                } else {
                    for (handler in eventHandlers) {
                        handler.handle(eventType, dataPayload, event.aggregateId)
                    }
                }

                event.processedAt = Instant.now()
                outboxRepository.save(event)
                meterRegistry.counter("outbox.processed").increment()
            } catch (e: Exception) {
                // Retry semantics: on handler exception, processedAt stays NULL →
                // event re-fetched on next cycle (every ${app.scheduling.outbox-delay:5000}ms).
                // No max-retry or backoff — acceptable for current volume.
                // Permanently failing events act as poison messages and retry indefinitely;
                // monitor outbox.failed metric to detect accumulation.
                log.error("Failed to process outbox event {}: {}", event.id, e.message)
                meterRegistry.counter("outbox.failed").increment()
            }
        }
    }

    private fun extractDataPayload(payload: String): String {
        val tree = objectMapper.readTree(payload)
        return if (tree is ObjectNode && tree.has("version") && tree.has("data")) {
            objectMapper.writeValueAsString(tree.get("data"))
        } else {
            payload
        }
    }
}
