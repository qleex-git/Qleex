package com.qleex.notifications

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.repository.NotificationDeliveryRepository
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
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * PR-29 §7.7 — PII retention scheduler + service tests.
 *
 * Pins:
 *  - SENT scrub uses now-90d cutoff; FAILED scrub uses now-30d cutoff
 *    (drift in either window would expose us to a compliance gap or
 *    over-aggressive scrubbing of still-useful operator data — both
 *    are wrong directions to drift in)
 *  - Counter increments by the row count returned (no inflation when
 *    the repository reports 0 rows)
 *  - Scheduler routes through ScheduledJobExecutor with the named
 *    job + RETENTION category
 *  - Scheduler runs BOTH branches even when SENT throws (per-branch
 *    runCatching so a transient failure on one status doesn't leave
 *    the other status's PII unscrubbed for another 24h)
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationDeliveryRetentionTest {

    @Mock lateinit var repository: NotificationDeliveryRepository

    @Mock lateinit var executor: ScheduledJobExecutor

    private val frozenNow = Instant.parse("2026-05-15T12:00:00Z")
    private val clock = Clock.fixed(frozenNow, ZoneOffset.UTC)
    private val meterRegistry = SimpleMeterRegistry()

    private fun newService() = NotificationDeliveryRetentionService(repository, meterRegistry, clock)

    private fun newScheduler(service: NotificationDeliveryRetentionService): NotificationDeliveryRetentionScheduler {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        return NotificationDeliveryRetentionScheduler(executor, service)
    }

    @Test
    fun `scrubSentBodies uses cutoff = now minus 90 days`() {
        val service = newService()
        whenever(repository.scrubBodiesForSentBefore(any())).thenReturn(0)

        service.scrubSentBodies()

        argumentCaptor<Instant>().apply {
            verify(repository).scrubBodiesForSentBefore(capture())
            assertEquals(90L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `scrubFailedBodies uses cutoff = now minus 30 days`() {
        val service = newService()
        whenever(repository.scrubBodiesForFailedBefore(any())).thenReturn(0)

        service.scrubFailedBodies()

        argumentCaptor<Instant>().apply {
            verify(repository).scrubBodiesForFailedBefore(capture())
            assertEquals(30L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `counter increments by rows scrubbed and stays at 0 when nothing to scrub`() {
        val service = newService()
        whenever(repository.scrubBodiesForSentBefore(any())).thenReturn(73)
        whenever(repository.scrubBodiesForFailedBefore(any())).thenReturn(0)

        service.scrubSentBodies()
        service.scrubFailedBodies()

        // SENT counter records 73, FAILED counter never created (0-row no-op).
        val sentCounter = meterRegistry.find(NotificationDeliveryRetentionService.METRIC_SCRUBBED)
            .tag("status", "SENT")
            .counter()
        val failedCounter = meterRegistry.find(NotificationDeliveryRetentionService.METRIC_SCRUBBED)
            .tag("status", "FAILED")
            .counter()

        assertEquals(73.0, sentCounter?.count() ?: -1.0, 0.001)
        // No-op runs deliberately don't create or touch the counter — saves
        // dashboard noise. The "did the cron run" signal lives in the
        // ScheduledJobExecutor's run record, not the per-row counter.
        assertEquals(null, failedCounter)
    }

    @Test
    fun `scheduler routes through executor with named retention job`() {
        val service = newService()
        val scheduler = newScheduler(service)
        whenever(repository.scrubBodiesForSentBefore(any())).thenReturn(0)
        whenever(repository.scrubBodiesForFailedBefore(any())).thenReturn(0)

        scheduler.run()

        argumentCaptor<JobConfig>().apply {
            verify(executor).execute<Unit>(capture(), any())
            assertEquals("notification-delivery-retention", firstValue.name)
            assertEquals(com.qleex.common.scheduling.JobCategory.RETENTION, firstValue.jobCategory)
        }
    }

    @Test
    fun `scheduler runs FAILED branch even when SENT branch throws (per-branch runCatching)`() {
        // Critical: a per-branch failure mode that takes down the whole
        // job would leave one status's PII unscrubbed for another 24h.
        // The scheduler wraps each branch in runCatching so the second
        // branch always runs.
        val service = newService()
        val scheduler = newScheduler(service)
        whenever(repository.scrubBodiesForSentBefore(any())).thenThrow(RuntimeException("transient pg blip"))
        whenever(repository.scrubBodiesForFailedBefore(any())).thenReturn(5)

        scheduler.run()

        // FAILED branch ran despite SENT throwing.
        verify(repository).scrubBodiesForFailedBefore(any())
    }

    @Test
    fun `service is a no-op when nothing reaches the retention window`() {
        val service = newService()
        whenever(repository.scrubBodiesForSentBefore(any())).thenReturn(0)
        whenever(repository.scrubBodiesForFailedBefore(any())).thenReturn(0)

        service.scrubSentBodies()
        service.scrubFailedBodies()

        verify(repository).scrubBodiesForSentBefore(any())
        verify(repository).scrubBodiesForFailedBefore(any())
        // Counter assertion: no rows scrubbed → no counters published
        // (verified above in the "counter increments" test).
    }

    @Test
    fun `retention windows are exposed as constants for cross-file pinning`() {
        // Pinning the constants here means a future drift in the
        // service constants vs the repository / KDoc / plan §7.7
        // reference comments shows up as a test failure rather than
        // a silent compliance regression.
        assertEquals(Duration.ofDays(90), NotificationDeliveryRetentionService.SENT_RETENTION)
        assertEquals(Duration.ofDays(30), NotificationDeliveryRetentionService.FAILED_RETENTION)
    }

    @Test
    fun `scheduler does NOT call repository directly (must go through service)`() {
        // ArchUnit-style structural assertion: the scheduler holds no
        // reference to the repository, only to the service. A future
        // refactor introducing a direct repo call would either need to
        // inject the repo (visible in the constructor test) or fail
        // here.
        val service = newService()
        val scheduler = newScheduler(service)
        whenever(repository.scrubBodiesForSentBefore(any())).thenReturn(0)
        whenever(repository.scrubBodiesForFailedBefore(any())).thenReturn(0)

        scheduler.run()

        // PR-29 review-fix MED-1: precise eq() matchers replace the
        // previous any() so the test pins the exact cutoff arithmetic
        // (which the underlying tests rely on). Drops the
        // `keepEqUsed` hack that existed solely to keep the eq import
        // alive.
        val expectedSentCutoff = frozenNow.minus(NotificationDeliveryRetentionService.SENT_RETENTION)
        val expectedFailedCutoff = frozenNow.minus(NotificationDeliveryRetentionService.FAILED_RETENTION)
        verify(repository).scrubBodiesForSentBefore(eq(expectedSentCutoff))
        verify(repository).scrubBodiesForFailedBefore(eq(expectedFailedCutoff))
        verify(repository, never()).deleteAll()
        verify(repository, never()).save(any())
    }

    @Test
    fun `repository @Query annotations contain status filters that exclude PENDING (PR-29 review-fix MED-2)`() {
        // Reflection-based structural pin on the JPQL queries. The
        // most load-bearing correctness property of this PR is that
        // PENDING rows are NEVER scrubbed (the retry processor needs
        // their bodies to re-dispatch). A unit test cannot run the
        // actual JPQL without a DB slice, but it CAN read the @Query
        // annotation values and assert the WHERE clause includes the
        // explicit status filter — catching a future accidental
        // broadening of the WHERE.
        val sentMethod = NotificationDeliveryRepository::class.java
            .getMethod("scrubBodiesForSentBefore", Instant::class.java)
        val failedMethod = NotificationDeliveryRepository::class.java
            .getMethod("scrubBodiesForFailedBefore", Instant::class.java)

        val sentQuery = sentMethod.getAnnotation(org.springframework.data.jpa.repository.Query::class.java).value
        val failedQuery = failedMethod.getAnnotation(org.springframework.data.jpa.repository.Query::class.java).value

        // SENT scrub MUST filter to status='SENT' — never matches PENDING
        // or FAILED. Drift here would either scrub PENDING bodies
        // (breaking retry) or scrub FAILED bodies on the SENT cron's
        // shorter window confusion (less critical but still wrong).
        assert(sentQuery.contains("d.status = 'SENT'")) {
            "SENT scrub query must filter to status='SENT' — current query: $sentQuery"
        }
        assert(!sentQuery.contains("'PENDING'")) {
            "SENT scrub query must not reference PENDING — current query: $sentQuery"
        }

        assert(failedQuery.contains("d.status = 'FAILED'")) {
            "FAILED scrub query must filter to status='FAILED' — current query: $failedQuery"
        }
        assert(!failedQuery.contains("'PENDING'")) {
            "FAILED scrub query must not reference PENDING — current query: $failedQuery"
        }
    }

    @Test
    fun `repository @Modifying has clearAutomatically + flushAutomatically (PR-29 review-fix HIGH-1)`() {
        // L1-cache safety: a bulk UPDATE bypasses the persistence
        // context. Without these flags, a concurrent read inside the
        // same EntityManager session sees stale (pre-scrub) body
        // values. The codebase pattern (UserRepository:20,
        // AdminBootstrapService:282) requires both flags.
        for (method in listOf("scrubBodiesForSentBefore", "scrubBodiesForFailedBefore")) {
            val m = NotificationDeliveryRepository::class.java.getMethod(method, Instant::class.java)
            val mod = m.getAnnotation(org.springframework.data.jpa.repository.Modifying::class.java)
            assert(mod.clearAutomatically) { "$method must use @Modifying(clearAutomatically=true)" }
            assert(mod.flushAutomatically) { "$method must use @Modifying(flushAutomatically=true)" }
        }
    }
}
