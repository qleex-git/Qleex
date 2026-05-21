package com.qleex.common.outbox

import io.micrometer.core.instrument.MeterRegistry
import io.sentry.Sentry
import org.slf4j.LoggerFactory
import org.springframework.dao.TransientDataAccessException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.client.RestClientException
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.net.SocketTimeoutException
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
                        // Wave 2b — per-handler observability without semantic
                        // change. We RETHROW so the outer catch updates retryCount
                        // / dead-letters as before — keeping the existing
                        // all-or-nothing rollback semantic intact. Wave 2c will
                        // introduce per-handler dedup table + flag-gated
                        // partial-success semantic; the observability foundation
                        // landed here makes that wave's metrics directly
                        // comparable.
                        val handlerName = handler::class.simpleName ?: "unknown"
                        val timerSample = io.micrometer.core.instrument.Timer.start(meterRegistry)
                        try {
                            handler.handle(eventType, dataPayload, event.aggregateId)
                            timerSample.stop(
                                meterRegistry.timer(
                                    "outbox.handler.duration",
                                    "handler", handlerName,
                                    "event_type", eventType.name,
                                    "outcome", "success",
                                ),
                            )
                        } catch (e: Exception) {
                            timerSample.stop(
                                meterRegistry.timer(
                                    "outbox.handler.duration",
                                    "handler", handlerName,
                                    "event_type", eventType.name,
                                    "outcome", "failure",
                                ),
                            )
                            meterRegistry.counter(
                                "outbox.handler.failure",
                                "handler", handlerName,
                                "event_type", eventType.name,
                                "transient", isTransient(e).toString(),
                                "exception", e::class.simpleName ?: "Exception",
                            ).increment()
                            // Capture in Sentry for cross-stack visibility. The
                            // outer log.error preserves the searchable Loki line;
                            // Sentry adds stacktrace + grouping.
                            Sentry.captureException(e)
                            throw e
                        }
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

    /**
     * Classify exceptions as transient (retryable — degraded dependency,
     * network blip, DB connection issue) vs non-transient (programming bug,
     * data corruption, permanent provider rejection). Drives the
     * `transient` metric label on `outbox.handler.failure` so alerts can
     * separate "external dep degraded" from "bug shipped".
     *
     * Conservative: unknown exception types default to non-transient so a
     * silent retry storm doesn't hide a bug.
     */
    private fun isTransient(e: Exception): Boolean = when (e) {
        is TransientDataAccessException -> true
        is RestClientException -> true
        is SocketTimeoutException -> true
        is java.net.ConnectException -> true
        else -> e.cause?.let { it as? Exception }?.let(::isTransient) ?: false
    }
}
