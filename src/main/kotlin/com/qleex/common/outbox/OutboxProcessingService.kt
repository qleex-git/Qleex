package com.qleex.common.outbox

import io.micrometer.core.instrument.MeterRegistry
import io.sentry.Sentry
import org.slf4j.LoggerFactory
import org.springframework.dao.TransientDataAccessException
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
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
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(OutboxProcessingService::class.java)

    private val handlerIndex: Map<DomainEventType, List<DomainEventHandler>> =
        handlers.flatMap { handler ->
            handler.supportedTypes().map { type -> type to handler }
        }.groupBy({ it.first }, { it.second })

    // H1 — programmatic transactions (not a single self-invoked @Transactional method,
    // which Spring's proxy would bypass). `claimTx` runs a short single-event claim;
    // `perEventTx` wraps that event's handlers so they keep the ambient transaction they
    // rely on (no handler had to become individually transactional). `failureTx`
    // re-records a failure in a fresh transaction when the per-event one rolled back.
    // All three are REQUIRED-vs-REQUIRES_NEW independent — see per-field notes.
    private val claimTx = TransactionTemplate(transactionManager)
    private val perEventTx = TransactionTemplate(transactionManager).apply {
        // REQUIRES_NEW documents intent; there is never an ambient tx here (claimTx has
        // already committed before this runs), so it behaves like REQUIRED in this graph.
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }
    private val failureTx = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    /**
     * H1 — claim-one-at-a-time outbox drain. Each iteration CLAIMS the single
     * next-oldest claimable event in a short transaction (select FOR UPDATE SKIP LOCKED,
     * stamp `claimed_at`, COMMIT → row lock releases immediately) and then processes it in
     * its OWN transaction, so the handlers' blocking network I/O (push/email/SMS/CalDAV)
     * never runs while a row lock or a batch-wide DB connection is held. Up to
     * `claimBatchSize` events are drained per tick; the rest wait for the next tick.
     *
     * Why one-at-a-time rather than claim-a-whole-batch-up-front: a batch claim stamps
     * every row's `claimed_at` at batch start, but the events are processed serially — so
     * under a degraded provider the tail of a large batch would sit claimed-but-unprocessed
     * long enough to age past the visibility window and be reclaimed (and double-dispatched)
     * by another pod. Claiming right before processing keeps every claim's timestamp fresh,
     * so an in-flight event is never stale.
     *
     * Retry cadence: a HANDLED failure clears `claimed_at`, so the NEXT tick (~5s) retries it —
     * fast, without a same-tick storm because [claimNext] excludes the ids already attempted this
     * tick (tracked in `attempted`). A pod CRASH (the per-event tx never commits, so the clear
     * never persists) leaves `claimed_at` stamped and is recovered only once it ages past the
     * visibility window — failures retry fast, crashes recover slow. If the per-event tx rolled
     * back before its retry bookkeeping could persist, [recordFailureInNewTx] re-records it in a
     * fresh tx so retryCount still advances toward dead-letter. Multi-pod safety: SKIP LOCKED keeps
     * two pods off the same row, and the window keeps a second pod off a fresh in-flight claim.
     */
    fun processEvents() {
        var drained = 0
        val perTickCap = outboxFeatureFlag.claimBatchSize
        // Events this tick has already attempted. A handled failure clears the event's
        // claimed_at so the NEXT tick retries it immediately (~5s), but that also makes it
        // claimable again within THIS tick — excluding attempted ids stops the claim loop from
        // re-processing it while still advancing to fresh events.
        val attempted = LinkedHashSet<java.util.UUID>()
        while (drained < perTickCap) {
            val event = claimTx.execute { claimNext(attempted) } ?: break
            attempted.add(event.id!!)
            drained++
            // dispatchClaimedEvent returns its outcome but fires NO counters — perEventTx.execute
            // returns only AFTER a successful commit, so we count the outcome here. A rolled-back
            // attempt therefore never increments a success/failure counter (that would double-count
            // against recordFailureInNewTx, and would mis-count a "processed" that never committed).
            val outcome: EventOutcome? = try {
                perEventTx.execute { dispatchClaimedEvent(event) }
            } catch (e: Exception) {
                // The per-event transaction failed to COMMIT (e.g. a handler DB write marked it
                // rollback-only, or a DB outage) — dispatchClaimedEvent's in-memory bookkeeping was
                // discarded with the rollback.
                log.error("Per-event transaction failed for outbox event {}: {}", event.id, e.message)
                Sentry.captureException(e)
                meterRegistry.counter("outbox.event_tx_failed").increment()
                null
            }
            if (outcome != null) {
                when (outcome) {
                    EventOutcome.PROCESSED -> meterRegistry.counter("outbox.processed").increment()
                    EventOutcome.SKIPPED -> meterRegistry.counter("outbox.skipped").increment()
                    EventOutcome.FAILED -> {
                        meterRegistry.counter("outbox.failed").increment()
                        if (event.deadLetteredAt != null) meterRegistry.counter("outbox.dead_lettered").increment()
                    }
                }
            } else {
                // Re-record the failure in a FRESH transaction so retryCount advances and the
                // event eventually dead-letters instead of reclaiming forever (the rolled-back
                // per-event tx lost that bookkeeping). It owns its own failure/dead-letter counters.
                recordFailureInNewTx(event.id!!)
            }
        }
    }

    private enum class EventOutcome { PROCESSED, SKIPPED, FAILED }

    /**
     * Claim the single next-oldest claimable event: select it FOR UPDATE SKIP LOCKED,
     * stamp `claimed_at = now`, and let the surrounding [claimTx] commit (releasing the
     * lock). Returns null when nothing is claimable. `staleBefore` is recomputed here so a
     * long tick still measures the visibility window from the current instant.
     *
     * CONVENTION: the returned entity is DETACHED once [claimTx] commits (it is then processed
     * in a separate [perEventTx]). There is no `@Version` column to catch a silently-dropped
     * write, so EVERY field mutation on this entity in [dispatchClaimedEvent] MUST be followed
     * by an explicit `outboxRepository.save(...)` (a JPA merge on the non-null id) — do not rely
     * on dirty-checking. [recordFailureInNewTx] deliberately re-loads via `findById` instead of
     * reusing this detached instance.
     */
    private fun claimNext(attempted: Set<java.util.UUID>): OutboxEvent? {
        val staleBefore = Instant.now(clock).minusSeconds(outboxFeatureFlag.claimVisibilityTimeout.seconds)
        // Empty NOT IN () is invalid SQL, so use the plain query until something has been attempted.
        val candidate = if (attempted.isEmpty()) {
            outboxRepository.findClaimableForUpdate(staleBefore, 1)
        } else {
            outboxRepository.findClaimableForUpdateExcluding(staleBefore, attempted, 1)
        }
        val event = candidate.firstOrNull() ?: return null
        event.claimedAt = Instant.now(clock)
        outboxRepository.save(event)
        return event
    }

    /**
     * Re-record a per-event failure in its own transaction when the per-event transaction
     * rolled back (so its in-line retry bookkeeping was discarded). Without this a handler
     * whose DB write deterministically marks the tx rollback-only would never advance
     * retryCount → never dead-letter → reclaim forever. Clears `claimed_at` (retry next tick,
     * consistent with dispatchClaimedEvent's handled-failure path — the current tick already
     * excludes this id via its attempted set).
     *
     * Owns the `outbox.failed` / `outbox.dead_lettered` counters for THIS path and increments
     * them AFTER the save inside the same committing transaction, so a rolled-back attempt (the
     * reason we are here) never counts and dispatchClaimedEvent's outcome-based counting in
     * processEvents never double-counts the same failure.
     */
    private fun recordFailureInNewTx(eventId: java.util.UUID) {
        failureTx.executeWithoutResult {
            val event = outboxRepository.findById(eventId).orElse(null)
            if (event == null || event.processedAt != null) return@executeWithoutResult
            event.retryCount += 1
            event.lastFailedAt = Instant.now(clock)
            event.lastError = "per-event transaction rolled back"
            event.claimedAt = null
            val deadLettered = event.retryCount >= OutboxEvent.DEAD_LETTER_THRESHOLD
            if (deadLettered) event.deadLetteredAt = Instant.now(clock)
            outboxRepository.save(event)
            meterRegistry.counter("outbox.failed").increment()
            if (deadLettered) {
                meterRegistry.counter("outbox.dead_lettered").increment()
                log.warn(
                    "Outbox event {} exceeded retry budget ({} attempts) — dead-lettered",
                    event.id, event.retryCount,
                )
            }
        }
    }

    /**
     * Process a single already-claimed event within the caller's per-event transaction:
     * dispatch handlers (all-or-nothing or per-handler dedup), then mark `processed_at`; on
     * failure bump retry / dead-letter. Handler failures are caught here (not propagated) so
     * successful per-handler dedup rows and the retry bump commit with this event's transaction.
     *
     * Returns the [EventOutcome] but fires NO counters — the caller counts the outcome only
     * after the per-event transaction actually commits (see processEvents), so a rolled-back
     * attempt never mis-counts a "processed" or double-counts a failure.
     */
    private fun dispatchClaimedEvent(event: OutboxEvent): EventOutcome {
        try {
            val eventType = try {
                DomainEventType.valueOf(event.eventType)
            } catch (_: IllegalArgumentException) {
                log.warn("Unknown event type: {}", event.eventType)
                event.processedAt = Instant.now(clock)
                outboxRepository.save(event)
                return EventOutcome.SKIPPED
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
            return EventOutcome.PROCESSED
        } catch (e: Exception) {
            log.error("Failed to process outbox event {}: {}", event.id, e.message)
            event.retryCount += 1
            event.lastFailedAt = Instant.now(clock)
            event.lastError = e.message?.take(512)
            // Clear the claim so the retry fires on the NEXT tick (~5s), not after the full
            // visibility window. Same-tick re-processing is prevented by processEvents' attempted-id
            // exclusion (claimNext skips ids already tried this tick), so clearing here is safe. A
            // crash (this tx never commits) leaves claimed_at stamped and correctly defers to the
            // window — failures retry fast, crashes recover slow.
            event.claimedAt = null
            if (event.retryCount >= OutboxEvent.DEAD_LETTER_THRESHOLD) {
                event.deadLetteredAt = Instant.now(clock)
                log.warn(
                    "Outbox event {} exceeded retry budget ({} attempts) — dead-lettered",
                    event.id, event.retryCount,
                )
            }
            outboxRepository.save(event)
            return EventOutcome.FAILED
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
            "OutboxEvent.id is null — should not happen for persisted rows from findClaimableForUpdate"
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
