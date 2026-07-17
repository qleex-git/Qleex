package com.qleex.common.outbox

import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class OutboxProcessorTest {

    @Mock lateinit var outboxRepository: OutboxRepository

    @Mock lateinit var handler: DomainEventHandler

    @Mock lateinit var objectMapper: ObjectMapper

    @Mock lateinit var executor: ScheduledJobExecutor

    // Wave 2c — these two are now required by OutboxProcessingService. The
    // outer routing path here doesn't exercise per-handler dedup (this
    // test exists for the executor/processor glue), so the flag stays
    // off via the default-false mock and the repo never gets touched.
    @Mock lateinit var outboxFeatureFlag: OutboxFeatureFlag

    @Mock lateinit var handlerRunRepository: OutboxHandlerRunRepository

    // H1 — two-phase processing uses TransactionTemplate(txManager). A bare mock is
    // enough: getTransaction returns null (default), the callbacks ignore the status,
    // and commit/rollback are no-ops — so execute {} runs the callback synchronously.
    @Mock lateinit var transactionManager: org.springframework.transaction.PlatformTransactionManager

    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var processingService: OutboxProcessingService
    private lateinit var outboxProcessor: OutboxProcessor

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        // Default claim knobs so processEvents() can compute the visibility window / batch size.
        whenever(outboxFeatureFlag.claimVisibilityTimeout).thenReturn(java.time.Duration.ofMinutes(5))
        whenever(outboxFeatureFlag.claimBatchSize).thenReturn(50)
        // TransactionTemplate passes the status into the callback; Spring is @NullMarked,
        // so a null status would trip Kotlin's non-null intrinsic. Return a real status.
        whenever(transactionManager.getTransaction(any()))
            .thenReturn(org.springframework.transaction.support.SimpleTransactionStatus())
        whenever(handler.supportedTypes()).thenReturn(
            setOf(
                DomainEventType.BOOKING_CREATED,
                DomainEventType.BOOKING_CONFIRMED,
                DomainEventType.BOOKING_CANCELLED,
                DomainEventType.AUTO_NO_SHOW,
                DomainEventType.REMINDER_24H,
                DomainEventType.REMINDER_1H,
            )
        )
        processingService = OutboxProcessingService(
            outboxRepository, listOf(handler), objectMapper, meterRegistry,
            java.time.Clock.systemUTC(), outboxFeatureFlag, handlerRunRepository,
            transactionManager,
        )
        outboxProcessor = OutboxProcessor(executor, processingService)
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

    @Test
    fun `processOutbox calls executor and delegates to processing service`() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(emptyList())

        outboxProcessor.processOutbox()

        verify(executor).execute<Unit>(any(), any())
    }

    @Test
    fun `processEvents does nothing when no unprocessed events`() {
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(emptyList())

        processingService.processEvents()

        verify(handler, never()).handle(any(), any(), any())
    }

    @Test
    fun `processEvents dispatches BOOKING_CREATED to handler and marks processed`() {
        val event = testEvent("BOOKING_CREATED")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("""{"extracted":"data"}""")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        verify(handler).handle(eq(DomainEventType.BOOKING_CREATED), eq("""{"extracted":"data"}"""), eq(event.id!!))
        assertNotNull(event.processedAt)
        // H1 two-phase: saved once in the CLAIM tx (claimed_at) and once in the
        // per-event tx (processed_at).
        verify(outboxRepository, times(2)).save(event)
        assertEquals(1.0, meterRegistry.counter("outbox.processed").count())
    }

    @Test
    fun `processEvents dispatches BOOKING_CONFIRMED to handler`() {
        val event = testEvent("BOOKING_CONFIRMED")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        verify(handler).handle(eq(DomainEventType.BOOKING_CONFIRMED), eq("{}"), eq(event.id!!))
        assertNotNull(event.processedAt)
    }

    @Test
    fun `processEvents dispatches BOOKING_CANCELLED to handler`() {
        val event = testEvent("BOOKING_CANCELLED")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        verify(handler).handle(eq(DomainEventType.BOOKING_CANCELLED), eq("{}"), eq(event.id!!))
    }

    @Test
    fun `processEvents dispatches AUTO_NO_SHOW to handler`() {
        val event = testEvent("AUTO_NO_SHOW")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        verify(handler).handle(eq(DomainEventType.AUTO_NO_SHOW), eq("{}"), eq(event.id!!))
    }

    @Test
    fun `processEvents dispatches REMINDER_24H to handler`() {
        val event = testEvent("REMINDER_24H")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        verify(handler).handle(eq(DomainEventType.REMINDER_24H), eq("{}"), eq(event.id!!))
    }

    @Test
    fun `processEvents dispatches REMINDER_1H to handler`() {
        val event = testEvent("REMINDER_1H")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        verify(handler).handle(eq(DomainEventType.REMINDER_1H), eq("{}"), eq(event.id!!))
    }

    @Test
    fun `processEvents continues processing after failure on one event`() {
        val event1 = testEvent("BOOKING_CREATED")
        val event2 = testEvent("BOOKING_CONFIRMED")
        // Claim-one-at-a-time with attempted-id exclusion: the first claim (nothing attempted)
        // returns event1; subsequent claims exclude it and return event2, then nothing.
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event1))
        whenever(outboxRepository.findClaimableForUpdateExcluding(any(), any(), any()))
            .thenReturn(listOf(event2), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        // First event throws, second succeeds
        doThrow(RuntimeException("Telegram error"))
            .doNothing()
            .whenever(handler).handle(any(), any(), any())
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        assertNull(event1.processedAt)
        assertNotNull(event2.processedAt)
        assertEquals(1.0, meterRegistry.counter("outbox.failed").count())
        assertEquals(1.0, meterRegistry.counter("outbox.processed").count())
    }

    // H1 review — the committed=false recovery path (per-event tx fails to COMMIT, e.g. a
    // handler DB write marked it rollback-only). recordFailureInNewTx must re-record the
    // failure in a fresh tx (so retryCount advances toward dead-letter), and the rolled-back
    // attempt must NOT count outbox.processed. Force it by making the per-event commit throw.
    @Test
    fun `per-event commit failure re-records the failure in a fresh tx without double-counting`() {
        val event = testEvent("BOOKING_CREATED")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }
        // commit order: claim (ok), per-event (FAILS), recovery (ok).
        doNothing().doThrow(RuntimeException("commit failed")).doNothing()
            .whenever(transactionManager).commit(any())
        // recordFailureInNewTx re-loads the row — which, having rolled back, is unprocessed at retryCount 0.
        val reloaded = testEvent("BOOKING_CREATED", id = event.id!!)
        whenever(outboxRepository.findById(event.id!!)).thenReturn(java.util.Optional.of(reloaded))

        processingService.processEvents()

        assertEquals(1.0, meterRegistry.counter("outbox.event_tx_failed").count())
        assertEquals(1.0, meterRegistry.counter("outbox.failed").count()) // exactly once, from recordFailureInNewTx
        assertEquals(0.0, meterRegistry.counter("outbox.processed").count()) // rolled-back attempt not counted
        assertEquals(1, reloaded.retryCount)
        assertNull(reloaded.deadLetteredAt)
    }

    // H1 review — the dead_lettered metric must fire EXACTLY once even when the attempt that
    // crosses the threshold is the one whose commit fails (previously dispatchClaimedEvent fired
    // it before the doomed save, then recordFailureInNewTx fired it again → double-count).
    @Test
    fun `dead-letter counter fires exactly once when the commit fails on the threshold attempt`() {
        val event = testEvent("BOOKING_CREATED")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }
        doThrow(RuntimeException("handler failed")).whenever(handler).handle(any(), any(), any())
        doNothing().doThrow(RuntimeException("commit failed")).doNothing()
            .whenever(transactionManager).commit(any())
        // Reload is one short of the threshold, so recordFailureInNewTx crosses it.
        val reloaded = testEvent("BOOKING_CREATED", id = event.id!!)
            .apply { retryCount = OutboxEvent.DEAD_LETTER_THRESHOLD - 1 }
        whenever(outboxRepository.findById(event.id!!)).thenReturn(java.util.Optional.of(reloaded))

        processingService.processEvents()

        assertEquals(1.0, meterRegistry.counter("outbox.dead_lettered").count())
        assertEquals(1.0, meterRegistry.counter("outbox.failed").count())
        assertEquals(OutboxEvent.DEAD_LETTER_THRESHOLD, reloaded.retryCount)
        assertNotNull(reloaded.deadLetteredAt)
    }

    @Test
    fun `processEvents skips unknown event type`() {
        val event = testEvent("UNKNOWN_EVENT")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        verify(handler, never()).handle(any(), any(), any())
        assertNotNull(event.processedAt)
        assertEquals(1.0, meterRegistry.counter("outbox.skipped").count())
    }

    @Test
    fun `processEvents emits per-handler observability metrics on success (Wave 2b)`() {
        val event = testEvent("BOOKING_CREATED")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        // Duration timer tagged success exists, failure timer does not.
        val successTimer = meterRegistry.find("outbox.handler.duration")
            .tag("event_type", "BOOKING_CREATED")
            .tag("outcome", "success")
            .timer()
        val failureTimer = meterRegistry.find("outbox.handler.duration")
            .tag("event_type", "BOOKING_CREATED")
            .tag("outcome", "failure")
            .timer()
        assertNotNull(successTimer)
        assertEquals(1L, successTimer?.count() ?: 0L)
        assertNull(failureTimer)
    }

    @Test
    fun `processEvents emits outbox_handler_failure with transient=false on RuntimeException (Wave 2b)`() {
        // Generic RuntimeException is NOT in the isTransient allowlist (only
        // TransientDataAccessException / RestClientException / network types).
        // So alerts can route this to "ship the bug" instead of "retry storm".
        val event = testEvent("BOOKING_CREATED")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        doThrow(RuntimeException("oops")).whenever(handler).handle(any(), any(), any())
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        val failureCounter = meterRegistry.find("outbox.handler.failure")
            .tag("event_type", "BOOKING_CREATED")
            .tag("transient", "false")
            .tag("exception", "RuntimeException")
            .counter()
        assertNotNull(failureCounter)
        assertEquals(1.0, failureCounter?.count() ?: -1.0)
        // Outer outbox.failed counter still ticks — semantic preserved.
        assertEquals(1.0, meterRegistry.counter("outbox.failed").count())
    }

    @Test
    fun `processEvents emits outbox_handler_failure with transient=true on RestClientException (Wave 2b)`() {
        // RestClientException = external HTTP call failed; retry is the
        // right move. Alerts on transient should be warn (not page).
        val event = testEvent("BOOKING_CREATED")
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(true)
        whenever(mockTree.has("data")).thenReturn(true)
        val dataNode = mock<ObjectNode>()
        whenever(mockTree.get("data")).thenReturn(dataNode)
        whenever(objectMapper.readTree("{}")).thenReturn(mockTree)
        whenever(objectMapper.writeValueAsString(dataNode)).thenReturn("{}")
        doThrow(org.springframework.web.client.RestClientException("502 from telegram"))
            .whenever(handler).handle(any(), any(), any())
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        val transientFailure = meterRegistry.find("outbox.handler.failure")
            .tag("transient", "true")
            .counter()
        assertNotNull(transientFailure)
        assertEquals(1.0, transientFailure?.count() ?: -1.0)
    }

    @Test
    fun `processEvents handles legacy payload without version wrapper`() {
        val legacyPayload = """{"masterChatId":123}"""
        val event = OutboxEvent(
            aggregateType = "BOOKING",
            aggregateId = UUID.randomUUID(),
            eventType = "BOOKING_CREATED",
            payload = legacyPayload,
        )
        val field = OutboxEvent::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(event, UUID.randomUUID())
        whenever(outboxRepository.findClaimableForUpdate(any(), any())).thenReturn(listOf(event), emptyList())
        val mockTree = mock<ObjectNode>()
        whenever(mockTree.has("version")).thenReturn(false)
        whenever(objectMapper.readTree(legacyPayload)).thenReturn(mockTree)
        whenever(outboxRepository.save(any<OutboxEvent>())).thenAnswer { it.arguments[0] }

        processingService.processEvents()

        // Legacy payload passed as-is to handler
        verify(handler).handle(eq(DomainEventType.BOOKING_CREATED), eq(legacyPayload), eq(event.id!!))
        assertNotNull(event.processedAt)
    }
}
