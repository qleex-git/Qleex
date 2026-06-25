package com.qleex.retention

import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Pin for [RetentionScheduler] — the deletion RUNNER that iterates every
 * [RetentionPolicy] bean injected by Spring and aggregates deletion counts.
 *
 * What this test pins:
 *  - Routes through [ScheduledJobExecutor] with the named `data-retention`
 *    job under the RETENTION category.
 *  - Anchors cutoff arithmetic on the injected [Clock] (passes `Instant.now(clock)`
 *    to each policy) — never `Instant.now()` directly, keeping the run deterministic.
 *  - Invokes EVERY policy on the happy path and emits a per-policy
 *    `cleanup.deleted_count{policy=...}` Micrometer counter with the row count.
 *  - FAIL_FAST failure semantics: when a policy throws, the scheduler emits
 *    `cleanup.failed{policy=...}` for the failing policy and ABORTS the run
 *    (re-throws). The executor mock emulates the real [ScheduledJobExecutor],
 *    which catches the throw into [JobResult.Failed] — so the exception does
 *    NOT escape `cleanup()`.
 *
 *    NOTE on "per-policy isolation": the policies are independent (no shared
 *    transaction — see [RetentionPolicy] KDoc), but the SCHEDULER is wired
 *    FAIL_FAST by design (loud failure preferred; on-call investigates). So a
 *    throwing policy STOPS iteration: policies registered after it are NOT run
 *    in the same tick. They get their next chance on the following daily cron.
 *    This test pins that real behaviour rather than a hypothetical
 *    continue-on-error semantic.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RetentionSchedulerTest {

    @Mock lateinit var executor: ScheduledJobExecutor

    private val frozenNow = Instant.parse("2026-05-21T03:00:00Z")
    private val clock = Clock.fixed(frozenNow, ZoneOffset.UTC)
    private val meterRegistry = SimpleMeterRegistry()

    /**
     * Wire the executor mock to behave like the real [ScheduledJobExecutor]:
     * run the work lambda, and if it throws, catch it into [JobResult.Failed]
     * (the production executor never lets a job exception escape `execute`).
     */
    private fun stubExecutorRunsWork() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            try {
                work.invoke()
                JobResult.Completed(Unit, 0L)
            } catch (e: Throwable) {
                JobResult.Failed(e)
            }
        }
    }

    private fun newScheduler(policies: List<RetentionPolicy>) =
        RetentionScheduler(policies, executor, meterRegistry, clock)

    /** A stub policy that reports [deleted] rows removed and never throws. */
    private fun policy(policyName: String, deleted: Int): RetentionPolicy =
        mock {
            on { name } doReturn policyName
            on { cleanup(any()) } doReturn deleted
        }

    /** A stub policy that throws on [RetentionPolicy.cleanup]. */
    private fun throwingPolicy(policyName: String): RetentionPolicy =
        mock {
            on { name } doReturn policyName
            on { cleanup(any()) } doThrow RuntimeException("pg blip")
        }

    @Test
    fun `routes through executor with named data-retention job in RETENTION category`() {
        stubExecutorRunsWork()
        val scheduler = newScheduler(listOf(policy("p1", 0)))

        scheduler.cleanup()

        argumentCaptor<JobConfig>().apply {
            verify(executor).execute<Unit>(capture(), any())
            assertEquals("data-retention", firstValue.name)
            assertEquals(JobCategory.RETENTION, firstValue.jobCategory)
        }
    }

    @Test
    fun `invokes every policy and anchors cutoff on the injected clock`() {
        stubExecutorRunsWork()
        val p1 = policy("p1", 0)
        val p2 = policy("p2", 0)
        val p3 = policy("p3", 0)
        val scheduler = newScheduler(listOf(p1, p2, p3))

        scheduler.cleanup()

        // Each policy is called with Instant.now(clock) == frozenNow.
        verify(p1).cleanup(eq(frozenNow))
        verify(p2).cleanup(eq(frozenNow))
        verify(p3).cleanup(eq(frozenNow))
    }

    @Test
    fun `emits per-policy deleted-count counter equal to the rows each policy reports`() {
        stubExecutorRunsWork()
        val scheduler = newScheduler(listOf(policy("alpha", 7), policy("beta", 0)))

        scheduler.cleanup()

        val alpha = meterRegistry.find("cleanup.deleted_count").tag("policy", "alpha").counter()
        val beta = meterRegistry.find("cleanup.deleted_count").tag("policy", "beta").counter()
        assertEquals(7.0, alpha?.count() ?: -1.0, 0.001)
        // The scheduler increments for every policy (even 0) — the counter exists at 0.
        assertEquals(0.0, beta?.count() ?: -1.0, 0.001)
    }

    @Test
    fun `a throwing policy increments cleanup_failed and is recorded as a failed run (FAIL_FAST)`() {
        stubExecutorRunsWork()
        val good = policy("good", 3)
        val bad = throwingPolicy("bad")
        val scheduler = newScheduler(listOf(good, bad))

        // Must NOT throw out of cleanup() — the executor catches it (emulated).
        scheduler.cleanup()

        // The policy BEFORE the failure ran and recorded its delete count.
        verify(good).cleanup(eq(frozenNow))
        val goodCounter = meterRegistry.find("cleanup.deleted_count").tag("policy", "good").counter()
        assertEquals(3.0, goodCounter?.count() ?: -1.0, 0.001)

        // The failing policy ran and recorded a failure counter.
        verify(bad).cleanup(eq(frozenNow))
        val failedCounter = meterRegistry.find("cleanup.failed").tag("policy", "bad").counter()
        assertEquals(1.0, failedCounter?.count() ?: -1.0, 0.001)
    }

    @Test
    fun `FAIL_FAST aborts iteration - a policy registered after the failing one is NOT run this tick`() {
        // Documents the real FAIL_FAST semantic: the scheduler re-throws on the
        // first failure, so policies after the failing one are skipped for this
        // run (they run on the next daily cron). This is intentional — policies
        // are independent (no shared tx) but the scheduler prefers a loud abort
        // over silently masking a systemic failure.
        stubExecutorRunsWork()
        val bad = throwingPolicy("bad")
        val laterPolicy = policy("later", 5)
        val scheduler = newScheduler(listOf(bad, laterPolicy))

        scheduler.cleanup()

        verify(bad).cleanup(eq(frozenNow))
        // The later policy never executed because the scheduler aborted.
        verify(laterPolicy, never()).cleanup(any())
        // And no deleted-count counter exists for it.
        assertEquals(null, meterRegistry.find("cleanup.deleted_count").tag("policy", "later").counter())
    }

    @Test
    fun `empty policy list is a no-op (still routes through the executor)`() {
        stubExecutorRunsWork()
        val scheduler = newScheduler(emptyList())

        scheduler.cleanup()

        verify(executor).execute<Unit>(any(), any())
    }

    @Test
    fun `scheduler holds no repository reference - all deletes go through policy beans`() {
        // Structural pin: the scheduler is "dumb" (per RetentionPolicy KDoc) —
        // it only iterates policy beans and never reaches a repository directly.
        // The constructor exposes only (policies, executor, meterRegistry, clock).
        stubExecutorRunsWork()
        val p1 = policy("p1", 1)
        val scheduler = newScheduler(listOf(p1))

        scheduler.cleanup()

        // The only deletion path is through the policy bean.
        verify(p1).cleanup(eq(frozenNow))
    }
}
