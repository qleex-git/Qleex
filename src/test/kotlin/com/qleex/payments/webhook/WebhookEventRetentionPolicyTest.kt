package com.qleex.payments.webhook

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Pin for [WebhookEventRetentionPolicy] — two-bucket retention:
 *   - successful (no error): 30d operational-evidence window
 *   - dead-letter (error set): 90d forensic window
 *
 * Both buckets run in one [WebhookEventRetentionPolicy.cleanup] call; the
 * returned count is the SUM. Per-bucket Micrometer counters
 * (`webhook_events.cleanup{type=success|dead_letter}`) are emitted so Grafana
 * panels keep working. A drift in either window is a compliance/forensics gap.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WebhookEventRetentionPolicyTest {

    @Mock lateinit var repository: WebhookEventRepository

    private val frozenNow = Instant.parse("2026-05-21T12:00:00Z")
    private val meterRegistry = SimpleMeterRegistry()

    private fun newPolicy(success: Long = 30, deadLetter: Long = 90) =
        WebhookEventRetentionPolicy(
            webhookEventRepository = repository,
            meterRegistry = meterRegistry,
            successRetentionDays = success,
            deadLetterRetentionDays = deadLetter,
        )

    @Test
    fun `success bucket uses cutoff = now minus 30 days`() {
        whenever(repository.deleteSuccessfulProcessedBefore(any())).thenReturn(0)
        whenever(repository.deleteFailedProcessedBefore(any())).thenReturn(0)

        newPolicy().cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteSuccessfulProcessedBefore(capture())
            assertEquals(30L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `dead-letter bucket uses cutoff = now minus 90 days`() {
        whenever(repository.deleteSuccessfulProcessedBefore(any())).thenReturn(0)
        whenever(repository.deleteFailedProcessedBefore(any())).thenReturn(0)

        newPolicy().cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteFailedProcessedBefore(capture())
            assertEquals(90L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `each bucket gets its own exact cutoff (no cross-wiring of windows)`() {
        whenever(repository.deleteSuccessfulProcessedBefore(any())).thenReturn(0)
        whenever(repository.deleteFailedProcessedBefore(any())).thenReturn(0)

        newPolicy().cleanup(frozenNow)

        verify(repository).deleteSuccessfulProcessedBefore(eq(frozenNow.minus(30, ChronoUnit.DAYS)))
        verify(repository).deleteFailedProcessedBefore(eq(frozenNow.minus(90, ChronoUnit.DAYS)))
    }

    @Test
    fun `cleanup returns the SUM of both buckets`() {
        whenever(repository.deleteSuccessfulProcessedBefore(any())).thenReturn(17)
        whenever(repository.deleteFailedProcessedBefore(any())).thenReturn(5)

        val deleted = newPolicy().cleanup(frozenNow)

        assertEquals(22, deleted)
    }

    @Test
    fun `cleanup returns zero when both buckets report nothing to delete`() {
        whenever(repository.deleteSuccessfulProcessedBefore(any())).thenReturn(0)
        whenever(repository.deleteFailedProcessedBefore(any())).thenReturn(0)

        val deleted = newPolicy().cleanup(frozenNow)

        assertEquals(0, deleted)
    }

    @Test
    fun `per-bucket Micrometer counters record their own row counts`() {
        whenever(repository.deleteSuccessfulProcessedBefore(any())).thenReturn(17)
        whenever(repository.deleteFailedProcessedBefore(any())).thenReturn(5)

        newPolicy().cleanup(frozenNow)

        val successCounter = meterRegistry.find("webhook_events.cleanup").tag("type", "success").counter()
        val deadLetterCounter = meterRegistry.find("webhook_events.cleanup").tag("type", "dead_letter").counter()
        assertEquals(17.0, successCounter?.count() ?: -1.0, 0.001)
        assertEquals(5.0, deadLetterCounter?.count() ?: -1.0, 0.001)
    }

    @Test
    fun `policy name is stable identifier 'webhook_events'`() {
        // RetentionScheduler tags `cleanup.deleted_count{policy="webhook_events"}`.
        assertEquals("webhook_events", newPolicy().name)
    }

    @Test
    fun `custom retention windows override respected`() {
        whenever(repository.deleteSuccessfulProcessedBefore(any())).thenReturn(0)
        whenever(repository.deleteFailedProcessedBefore(any())).thenReturn(0)

        newPolicy(success = 14, deadLetter = 60).cleanup(frozenNow)

        verify(repository).deleteSuccessfulProcessedBefore(eq(frozenNow.minus(14, ChronoUnit.DAYS)))
        verify(repository).deleteFailedProcessedBefore(eq(frozenNow.minus(60, ChronoUnit.DAYS)))
    }
}
