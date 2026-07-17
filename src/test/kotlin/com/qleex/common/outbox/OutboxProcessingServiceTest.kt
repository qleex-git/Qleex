package com.qleex.common.outbox

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

// Wave 2c — concrete test handlers. Production reads `handler::class.simpleName`
// to key into outbox_handler_runs; Mockito's interface-mocks all collide on
// "DomainEventHandler", so we use real classes to exercise the dedup keyspace.
private class HandlerA(private val behavior: () -> Unit = {}) : DomainEventHandler {
    val calls = AtomicInteger(0)
    override fun supportedTypes() = setOf(DomainEventType.BOOKING_CREATED)
    override fun handle(type: DomainEventType, payload: String) {}
    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        calls.incrementAndGet()
        behavior()
    }
}

private class HandlerB(private val behavior: () -> Unit = {}) : DomainEventHandler {
    val calls = AtomicInteger(0)
    override fun supportedTypes() = setOf(DomainEventType.BOOKING_CREATED)
    override fun handle(type: DomainEventType, payload: String) {}
    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        calls.incrementAndGet()
        behavior()
    }
}

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OutboxProcessingServiceTest {

    @Mock lateinit var outboxRepository: OutboxRepository

    @Mock lateinit var outboxFeatureFlag: OutboxFeatureFlag

    @Mock lateinit var handlerRunRepository: OutboxHandlerRunRepository

    // H1 — bare mock is enough for TransactionTemplate (getTransaction→null, callbacks
    // ignore the status, commit/rollback no-op → execute {} runs synchronously).
    @Mock lateinit var transactionManager: org.springframework.transaction.PlatformTransactionManager

    private val objectMapper = ObjectMapper()
    private val meterRegistry = SimpleMeterRegistry()
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-22T12:00:00Z"), ZoneOffset.UTC)

    private val aggregateId = UUID.randomUUID()
    private val eventId = UUID.randomUUID()
    private val payload = """{"version":1,"data":{"x":42}}"""

    private fun event(): OutboxEvent =
        OutboxEvent(
            aggregateType = "BOOKING",
            aggregateId = aggregateId,
            eventType = DomainEventType.BOOKING_CREATED.name,
            payload = payload,
            createdAt = clock.instant(),
            id = eventId,
        )

    private fun service(a: HandlerA, b: HandlerB): OutboxProcessingService {
        // Claim knobs used by the two-phase processEvents (LENIENT: harmless if a test
        // returns before the claim path). claimVisibilityTimeout MUST be non-null —
        // processEvents reads `.seconds` off it.
        whenever(outboxFeatureFlag.claimVisibilityTimeout).thenReturn(java.time.Duration.ofMinutes(5))
        whenever(outboxFeatureFlag.claimBatchSize).thenReturn(50)
        // TransactionTemplate passes the status into the callback; Spring is @NullMarked,
        // so a null status would trip Kotlin's non-null intrinsic. Return a real status.
        whenever(transactionManager.getTransaction(any()))
            .thenReturn(org.springframework.transaction.support.SimpleTransactionStatus())
        return OutboxProcessingService(
            outboxRepository, listOf(a, b), objectMapper, meterRegistry, clock,
            outboxFeatureFlag, handlerRunRepository, transactionManager,
        )
    }

    // ── Flag OFF (legacy all-or-nothing) ────────────────────────────────

    @Test
    fun `flag off — all handlers fire and processedAt set on success`() {
        whenever(outboxFeatureFlag.isPerHandlerProcessingEnabled).thenReturn(false)
        val ev = event()
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(ev), emptyList())
        val a = HandlerA()
        val b = HandlerB()

        service(a, b).processEvents()

        assertEquals(1, a.calls.get())
        assertEquals(1, b.calls.get())
        // Dedup repo is dormant when the flag is off.
        verify(handlerRunRepository, never()).save(any())
        verify(handlerRunRepository, never()).findById(any())
        assertNotNull(ev.processedAt)
    }

    @Test
    fun `flag off — first handler failure aborts the event for retry`() {
        whenever(outboxFeatureFlag.isPerHandlerProcessingEnabled).thenReturn(false)
        val ev = event()
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(ev), emptyList())
        val a = HandlerA(behavior = { throw RuntimeException("transient") })
        val b = HandlerB()

        service(a, b).processEvents()

        assertEquals(1, a.calls.get())
        // b never runs because a threw and the all-or-nothing path aborts.
        assertEquals(0, b.calls.get())
        assertNull(ev.processedAt)
        assertEquals(1, ev.retryCount)
        // H1 — a handled failure KEEPS the claim stamped (claimNext set it): the visibility
        // window is the retry backoff, and it stops the same-tick claim-one-at-a-time loop
        // from re-processing this event immediately. retryCount == 1 proves no same-tick retry.
        assertNotNull(ev.claimedAt)
    }

    // ── Flag ON (Wave 2c per-handler dedup) ─────────────────────────────

    @Test
    fun `flag on — fresh event runs both handlers and marks each as SENT`() {
        whenever(outboxFeatureFlag.isPerHandlerProcessingEnabled).thenReturn(true)
        whenever(handlerRunRepository.findById(any())).thenReturn(Optional.empty())
        val ev = event()
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(ev), emptyList())
        val a = HandlerA()
        val b = HandlerB()

        service(a, b).processEvents()

        assertEquals(1, a.calls.get())
        assertEquals(1, b.calls.get())
        val saved = ArgumentCaptor.forClass(OutboxHandlerRun::class.java)
        verify(handlerRunRepository, times(2)).save(saved.capture())
        saved.allValues.forEach {
            assertNotNull(it.processedAt)
            assertEquals(1, it.attempts)
            assertEquals(clock.instant(), it.lastAttemptedAt)
        }
        assertNotNull(ev.processedAt)
    }

    @Test
    fun `flag on — handlers with processedAt skip on outbox replay`() {
        whenever(outboxFeatureFlag.isPerHandlerProcessingEnabled).thenReturn(true)
        val ev = event()
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(ev), emptyList())
        // HandlerA already done on a prior tick; HandlerB still pending.
        whenever(handlerRunRepository.findById(eq(OutboxHandlerRunId(eventId, "HandlerA"))))
            .thenReturn(Optional.of(OutboxHandlerRun(
                OutboxHandlerRunId(eventId, "HandlerA"),
                processedAt = clock.instant().minusSeconds(60),
                attempts = 1,
            )))
        whenever(handlerRunRepository.findById(eq(OutboxHandlerRunId(eventId, "HandlerB"))))
            .thenReturn(Optional.empty())
        val a = HandlerA()
        val b = HandlerB()

        service(a, b).processEvents()

        assertEquals(0, a.calls.get())
        assertEquals(1, b.calls.get())
        assertEquals(1.0, meterRegistry.counter(
            "outbox.handler.dedup_skip",
            "handler", "HandlerA",
            "event_type", "BOOKING_CREATED",
        ).count())
    }

    @Test
    fun `flag on — failing handler increments attempts but does not block parent retry`() {
        whenever(outboxFeatureFlag.isPerHandlerProcessingEnabled).thenReturn(true)
        whenever(handlerRunRepository.findById(any())).thenReturn(Optional.empty())
        val ev = event()
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(ev), emptyList())
        val a = HandlerA(behavior = { throw RuntimeException("downstream blip") })
        val b = HandlerB()

        service(a, b).processEvents()

        // A's row is saved with last_error + attempts=1, no processedAt.
        // The outer catch increments retryCount; B never runs (A threw).
        val saved = ArgumentCaptor.forClass(OutboxHandlerRun::class.java)
        verify(handlerRunRepository, times(1)).save(saved.capture())
        val row = saved.value
        assertNull(row.processedAt)
        assertEquals(1, row.attempts)
        assertEquals("downstream blip", row.lastError)
        assertEquals("HandlerA", row.id.handlerName)
        assertEquals(0, b.calls.get())
        assertNull(ev.processedAt)
        assertEquals(1, ev.retryCount)
    }

    @Test
    fun `flag on — retry of a partially-completed event only runs remaining handlers`() {
        whenever(outboxFeatureFlag.isPerHandlerProcessingEnabled).thenReturn(true)
        val ev = event()
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(ev), emptyList())
        // Prior tick state: A succeeded, B failed twice.
        whenever(handlerRunRepository.findById(eq(OutboxHandlerRunId(eventId, "HandlerA"))))
            .thenReturn(Optional.of(OutboxHandlerRun(
                OutboxHandlerRunId(eventId, "HandlerA"),
                processedAt = clock.instant().minusSeconds(120),
                attempts = 1,
            )))
        whenever(handlerRunRepository.findById(eq(OutboxHandlerRunId(eventId, "HandlerB"))))
            .thenReturn(Optional.of(OutboxHandlerRun(
                OutboxHandlerRunId(eventId, "HandlerB"),
                processedAt = null,
                attempts = 2,
                lastError = "previous failure",
                lastAttemptedAt = clock.instant().minusSeconds(120),
            )))
        val a = HandlerA()
        val b = HandlerB()

        service(a, b).processEvents()

        assertEquals(0, a.calls.get())
        assertEquals(1, b.calls.get())
        val saved = ArgumentCaptor.forClass(OutboxHandlerRun::class.java)
        verify(handlerRunRepository, times(1)).save(saved.capture())
        val row = saved.value
        assertEquals("HandlerB", row.id.handlerName)
        assertNotNull(row.processedAt)
        assertEquals(3, row.attempts)
        assertNull(row.lastError)
        assertNotNull(ev.processedAt)
    }
}
