package com.qleex.payments

import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.webhook.WebhookEventRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DataRetentionSchedulerTest {

    @Mock lateinit var webhookEventRepository: WebhookEventRepository

    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
    private lateinit var scheduler: DataRetentionScheduler

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = DataRetentionScheduler(
            webhookEventRepository = webhookEventRepository,
            executor = executor,
            meterRegistry = meterRegistry,
            webhookRetentionDays = 30L,
            deadLetterRetentionDays = 90L,
        )
    }

    @Test
    fun `cleanup deletes old successful webhook events`() {
        whenever(webhookEventRepository.deleteSuccessfulProcessedBefore(any())).thenReturn(5)
        whenever(webhookEventRepository.deleteFailedProcessedBefore(any())).thenReturn(0)

        scheduler.cleanup()

        verify(webhookEventRepository).deleteSuccessfulProcessedBefore(any())
        assertEquals(5.0, meterRegistry.counter("cleanup.deleted_count", "table", "webhook_events", "type", "success").count(), 0.01)
    }

    @Test
    fun `cleanup deletes old dead-letter webhook events`() {
        whenever(webhookEventRepository.deleteSuccessfulProcessedBefore(any())).thenReturn(0)
        whenever(webhookEventRepository.deleteFailedProcessedBefore(any())).thenReturn(3)

        scheduler.cleanup()

        verify(webhookEventRepository).deleteFailedProcessedBefore(any())
        assertEquals(3.0, meterRegistry.counter("cleanup.deleted_count", "table", "webhook_events", "type", "dead_letter").count(), 0.01)
    }

    @Test
    fun `cleanup uses separate retention windows for success and dead-letter`() {
        whenever(webhookEventRepository.deleteSuccessfulProcessedBefore(any())).thenReturn(0)
        whenever(webhookEventRepository.deleteFailedProcessedBefore(any())).thenReturn(0)

        scheduler.cleanup()

        // Both delete methods should be called with different cutoffs
        val successCutoff = argumentCaptor<java.time.Instant>()
        val deadLetterCutoff = argumentCaptor<java.time.Instant>()
        verify(webhookEventRepository).deleteSuccessfulProcessedBefore(successCutoff.capture())
        verify(webhookEventRepository).deleteFailedProcessedBefore(deadLetterCutoff.capture())

        // dead-letter cutoff should be earlier (90 days back) than success cutoff (30 days back)
        assertTrue(
            deadLetterCutoff.firstValue.isBefore(successCutoff.firstValue),
            "Dead-letter cutoff (${ deadLetterCutoff.firstValue }) should be earlier than success cutoff (${ successCutoff.firstValue })"
        )
    }

    @Test
    fun `cleanup skips when lock not acquired`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        scheduler.cleanup()

        verify(webhookEventRepository, never()).deleteSuccessfulProcessedBefore(any())
        verify(webhookEventRepository, never()).deleteFailedProcessedBefore(any())
    }

    @Test
    fun `cleanup increments zero counts when nothing deleted`() {
        whenever(webhookEventRepository.deleteSuccessfulProcessedBefore(any())).thenReturn(0)
        whenever(webhookEventRepository.deleteFailedProcessedBefore(any())).thenReturn(0)

        scheduler.cleanup()

        assertEquals(0.0, meterRegistry.counter("cleanup.deleted_count", "table", "webhook_events", "type", "success").count(), 0.01)
        assertEquals(0.0, meterRegistry.counter("cleanup.deleted_count", "table", "webhook_events", "type", "dead_letter").count(), 0.01)
    }
}
