package com.qleex.common.outbox

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Clock
import java.time.Instant

@Service
class OutboxProcessingService(
    private val outboxRepository: OutboxRepository,
    handlers: List<DomainEventHandler>,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
    // F75: route every wall-clock read through injected Clock so tests can
    // freeze time deterministically (matches the convention applied across
    // the rest of the codebase by Batch 11).
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(OutboxProcessingService::class.java)

    private val handlerIndex: Map<DomainEventType, List<DomainEventHandler>> =
        handlers.flatMap { handler ->
            handler.supportedTypes().map { type -> type to handler }
        }.groupBy({ it.first }, { it.second })

    @Transactional
    fun processEvents() {
        // FOR UPDATE SKIP LOCKED — see OutboxRepository for why.
        // The transaction must stay open through the loop body so the
        // row locks survive until the COMMIT — they release the moment
        // we mark processed_at and the @Transactional method returns.
        val events = outboxRepository.findUnprocessedForUpdate()
        if (events.isEmpty()) return

        log.debug("Processing {} outbox events", events.size)
        for (event in events) {
            try {
                val eventType = try {
                    DomainEventType.valueOf(event.eventType)
                } catch (_: IllegalArgumentException) {
                    log.warn("Unknown event type: {}", event.eventType)
                    event.processedAt = Instant.now(clock)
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

                event.processedAt = Instant.now(clock)
                outboxRepository.save(event)
                meterRegistry.counter("outbox.processed").increment()
            } catch (e: Exception) {
                log.error("Failed to process outbox event {}: {}", event.id, e.message)
                event.retryCount += 1
                event.lastFailedAt = Instant.now(clock)
                event.lastError = e.message?.take(512)
                if (event.retryCount >= OutboxEvent.DEAD_LETTER_THRESHOLD) {
                    event.deadLetteredAt = Instant.now(clock)
                    meterRegistry.counter("outbox.dead_lettered").increment()
                    log.warn(
                        "Outbox event {} exceeded retry budget ({} attempts) — dead-lettered",
                        event.id, event.retryCount,
                    )
                }
                outboxRepository.save(event)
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
