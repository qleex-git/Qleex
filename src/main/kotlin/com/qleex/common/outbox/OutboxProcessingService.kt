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
    // Wave 2c — per-handler dedup gate + repo. Default flag is OFF
    // (existing all-or-nothing semantic preserved); when ON, handlers
    // that succeed get recorded in `outbox_handler_runs` so a retry of
    // the parent event skips the already-done work. See OutboxProperties.
    private val outboxFeatureFlag: OutboxFeatureFlag,
    private val handlerRunRepository: OutboxHandlerRunRepository,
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
                    // Wave 2c — fork on the feature flag. Both paths share
                    // the same per-handler timer + counter shape from
                    // Wave 2b so dashboards keep working.
                    if (outboxFeatureFlag.isPerHandlerProcessingEnabled) {
                        runHandlersPerHandlerDedup(event, eventType, dataPayload, eventHandlers)
                    } else {
                        runHandlersAllOrNothing(event, eventType, dataPayload, eventHandlers)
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

    /**
     * Legacy path (flag off). Wave 2b — per-handler observability with
     * existing all-or-nothing rollback: first failing handler aborts the
     * event, retry re-fires every handler including the ones that
     * already succeeded.
     */
    private fun runHandlersAllOrNothing(
        event: OutboxEvent,
        eventType: DomainEventType,
        dataPayload: String,
        eventHandlers: List<DomainEventHandler>,
    ) {
        for (handler in eventHandlers) {
            val handlerName = handler::class.simpleName ?: "unknown"
            val timerSample = io.micrometer.core.instrument.Timer.start(meterRegistry)
            try {
                // Pass the OUTBOX EVENT id (not aggregateId): handlers feed this into
                // TelegramDeliveryDedup / NotificationDelivery.outboxEventId, whose column
                // has an FK to outbox_events(id) and whose dedup key omits eventType (so it
                // must be unique per event, not per aggregate — a booking has many events
                // sharing one aggregateId).
                handler.handle(eventType, dataPayload, event.id!!)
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
                recordHandlerFailure(handlerName, eventType, e)
                throw e
            }
        }
    }

    /**
     * Wave 2c path (flag on). Handler successes are recorded in
     * `outbox_handler_runs`; retries skip already-completed handlers.
     * Wave 2b.5 made every handler in the wild safe under retry, so
     * the partial-success window is bounded — at worst one handler's
     * worth of retry traffic per failed run.
     *
     * The parent event is marked processed only when all handlers have
     * a non-null `processedAt`. Any failure throws to the outer loop,
     * which increments retry / dead-letters as before. On the retry,
     * we re-enter this method, look up the dedup rows for the event,
     * and skip the handlers that already succeeded.
     */
    private fun runHandlersPerHandlerDedup(
        event: OutboxEvent,
        eventType: DomainEventType,
        dataPayload: String,
        eventHandlers: List<DomainEventHandler>,
    ) {
        // Wave 2c review-fix — the dedup PK is keyed on the OUTBOX EVENT ID
        // (the row in outbox_events), not the domain aggregate id. Two
        // different events on the same aggregate (e.g. BOOKING_CREATED then
        // REMINDER_24H for the same booking) MUST get distinct dedup rows.
        // Plus V58's FK references outbox_events(id), so passing
        // aggregateId here would FK-violate on every insert.
        val outboxEventId = checkNotNull(event.id) {
            "OutboxEvent.id is null — should not happen for persisted rows from findUnprocessedForUpdate"
        }
        for (handler in eventHandlers) {
            val handlerName = handler::class.simpleName ?: "unknown"
            val runId = OutboxHandlerRunId(outboxEventId, handlerName)
            val existing = handlerRunRepository.findById(runId).orElse(null)
            if (existing?.processedAt != null) {
                meterRegistry.counter(
                    "outbox.handler.dedup_skip",
                    "handler", handlerName,
                    "event_type", eventType.name,
                ).increment()
                continue
            }

            val run = existing ?: OutboxHandlerRun(runId)
            val timerSample = io.micrometer.core.instrument.Timer.start(meterRegistry)
            run.attempts += 1
            run.lastAttemptedAt = Instant.now(clock)

            try {
                // Pass the OUTBOX EVENT id (not aggregateId): handlers feed this into
                // TelegramDeliveryDedup / NotificationDelivery.outboxEventId, whose column
                // has an FK to outbox_events(id) and whose dedup key omits eventType (so it
                // must be unique per event, not per aggregate — a booking has many events
                // sharing one aggregateId).
                handler.handle(eventType, dataPayload, event.id!!)
                run.processedAt = Instant.now(clock)
                run.lastError = null
                handlerRunRepository.save(run)
                timerSample.stop(
                    meterRegistry.timer(
                        "outbox.handler.duration",
                        "handler", handlerName,
                        "event_type", eventType.name,
                        "outcome", "success",
                    ),
                )
                meterRegistry.counter(
                    "outbox.handler.success",
                    "handler", handlerName,
                    "event_type", eventType.name,
                ).increment()
            } catch (e: Exception) {
                timerSample.stop(
                    meterRegistry.timer(
                        "outbox.handler.duration",
                        "handler", handlerName,
                        "event_type", eventType.name,
                        "outcome", "failure",
                    ),
                )
                run.lastError = e.message?.take(512)
                handlerRunRepository.save(run)
                recordHandlerFailure(handlerName, eventType, e)
                throw e
            }
        }
    }

    private fun recordHandlerFailure(handlerName: String, eventType: DomainEventType, e: Exception) {
        meterRegistry.counter(
            "outbox.handler.failure",
            "handler", handlerName,
            "event_type", eventType.name,
            "transient", isTransient(e).toString(),
            "exception", e::class.simpleName ?: "Exception",
        ).increment()
        // Capture in Sentry for cross-stack visibility. The outer
        // log.error preserves the searchable Loki line; Sentry adds
        // stacktrace + grouping.
        Sentry.captureException(e)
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
