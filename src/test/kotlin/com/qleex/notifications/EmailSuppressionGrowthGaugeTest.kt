package com.qleex.notifications

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.entity.EmailSuppression
import com.qleex.notifications.repository.EmailSuppressionRepository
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
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * PR-28 §10.4 — sender-reputation early-warning gauge tests.
 *
 * Pins:
 *  - All three reason gauges (HARD_BOUNCE / COMPLAINT / MANUAL) populate
 *    on poll
 *  - Window cutoff is exactly now-1h (alert window in the Prometheus
 *    rule is 1h — gauge cutoff must match or the dashboard shows a
 *    different number than the rule)
 *  - Inner-catch swallows DB errors so gauges keep last-known state
 *    (a transient outage MUST NOT clear an in-progress reputation
 *    alert by silently zeroing the count)
 *  - poll routes through ScheduledJobExecutor (singleton lock — two
 *    pods don't double-count)
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EmailSuppressionGrowthGaugeTest {

    @Mock lateinit var repository: EmailSuppressionRepository

    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()

    // Fixed clock pinned to a specific UTC instant — cutoff arithmetic
    // is testable without wall-clock skew.
    private val frozenNow = Instant.parse("2026-05-15T12:00:00Z")
    private val clock = Clock.fixed(frozenNow, ZoneOffset.UTC)

    private fun newGauge(): EmailSuppressionGrowthGauge {
        // Make the executor invoke the work block synchronously so the
        // test sees the side effects without coordinating with a real
        // executor. Same pattern as AuditChainHealthGaugeTest.
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        return EmailSuppressionGrowthGauge(repository, executor, clock, meterRegistry)
    }

    @Test
    fun `pollGrowthRates routes through ScheduledJobExecutor with singleton-lock config`() {
        val gauge = newGauge()
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(any(), any())).thenReturn(0L)

        gauge.pollGrowthRates()

        val configCaptor = argumentCaptor<JobConfig>()
        verify(executor).execute<Unit>(configCaptor.capture(), any())
        assertEquals("email-suppression-growth-poll", configCaptor.firstValue.name)
    }

    @Test
    fun `cutoff for the count query is exactly now minus 1h (matches Prometheus rule window)`() {
        val gauge = newGauge()
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(any(), any())).thenReturn(0L)
        val expectedCutoff = frozenNow.minusSeconds(3600)

        gauge.pollGrowthRates()

        // Pin the cutoff for each reason. If a future refactor drifts
        // the window from 1h, the dashboard would show one number and
        // the alert rule (which keeps the 1h window) would fire on a
        // different one — confusing operator response.
        for (reason in EmailSuppression.Reason.entries) {
            verify(repository).countByReasonAndCreatedAtGreaterThanEqual(eq(reason), eq(expectedCutoff))
        }
    }

    @Test
    fun `gauges populate per-reason on successful poll`() {
        val gauge = newGauge()
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(eq(EmailSuppression.Reason.HARD_BOUNCE), any()))
            .thenReturn(73L)
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(eq(EmailSuppression.Reason.COMPLAINT), any()))
            .thenReturn(5L)
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(eq(EmailSuppression.Reason.MANUAL), any()))
            .thenReturn(2L)

        gauge.pollGrowthRates()

        assertEquals(73.0, gauge.gaugeValue("HARD_BOUNCE"), 0.001)
        assertEquals(5.0, gauge.gaugeValue("COMPLAINT"), 0.001)
        assertEquals(2.0, gauge.gaugeValue("MANUAL"), 0.001)
    }

    @Test
    fun `inner catch keeps gauges at last-known state when DB throws (must NOT clear alert state)`() {
        // Critical: a transient DB outage during a poll must NOT zero
        // the gauges. If it did, an in-progress reputation incident
        // would silently clear from the dashboard the moment the DB
        // hiccupped, and the on-call operator would think the spike
        // resolved itself.
        val gauge = newGauge()

        // First poll succeeds — populates gauges.
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(eq(EmailSuppression.Reason.HARD_BOUNCE), any()))
            .thenReturn(150L)
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(eq(EmailSuppression.Reason.COMPLAINT), any()))
            .thenReturn(0L)
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(eq(EmailSuppression.Reason.MANUAL), any()))
            .thenReturn(0L)
        gauge.pollGrowthRates()
        assertEquals(150.0, gauge.gaugeValue("HARD_BOUNCE"), 0.001)

        // Second poll throws on the first DB call — gauge stays at 150.
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(any(), any()))
            .thenThrow(RuntimeException("pg unreachable"))
        gauge.pollGrowthRates()

        assertEquals(150.0, gauge.gaugeValue("HARD_BOUNCE"), 0.001)
    }

    @Test
    fun `primeOnStartup forwards to pollGrowthRates and populates gauges (PR-28 review-fix LOW-2)`() {
        // primeOnStartup wraps the call in runCatching → onFailure log,
        // so a regression that silently broke the dispatch (typo, lost
        // wiring) would be invisible. Pin that the priming call
        // actually populates the gauges from the repository.
        val gauge = newGauge()
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(eq(EmailSuppression.Reason.HARD_BOUNCE), any()))
            .thenReturn(42L)
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(eq(EmailSuppression.Reason.COMPLAINT), any()))
            .thenReturn(7L)
        whenever(repository.countByReasonAndCreatedAtGreaterThanEqual(eq(EmailSuppression.Reason.MANUAL), any()))
            .thenReturn(0L)

        gauge.primeOnStartup()

        assertEquals(42.0, gauge.gaugeValue("HARD_BOUNCE"), 0.001)
        assertEquals(7.0, gauge.gaugeValue("COMPLAINT"), 0.001)
        assertEquals(0.0, gauge.gaugeValue("MANUAL"), 0.001)
    }

    @Test
    fun `gauges default to 0 before first poll completes`() {
        val gauge = newGauge()
        // Nothing has run — gauges should be readable at 0.
        assertEquals(0.0, gauge.gaugeValue("HARD_BOUNCE"), 0.001)
        assertEquals(0.0, gauge.gaugeValue("COMPLAINT"), 0.001)
        assertEquals(0.0, gauge.gaugeValue("MANUAL"), 0.001)
    }

    // Reflection-free read of the gauge value via the SimpleMeterRegistry
    // search API. Mirrors the helper pattern in AuditChainHealthGaugeTest.
    private fun EmailSuppressionGrowthGauge.gaugeValue(reason: String): Double {
        val gauge = meterRegistry.find(EmailSuppressionGrowthGauge.GAUGE_NAME)
            .tag("reason", reason)
            .gauge() ?: return Double.NaN
        return gauge.value()
    }
}
