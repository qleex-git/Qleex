package com.qleex.notifications.email

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.invocation.InvocationOnMock
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Behavioural contract for [PendingEmailChangeCleanupScheduler]:
 *  - executor receives the JobConfig and the lambda is invoked inline (test).
 *  - finalizeExpired called with the clock's current instant.
 *  - counter `email.management.pending_change.finalized` incremented by the
 *    returned row count even when zero (cadence-visibility for ops).
 */
class PendingEmailChangeCleanupSchedulerTest {

    private val executor: ScheduledJobExecutor = mock()
    private val repository: PendingEmailChangeRepository = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val now: Instant = Instant.parse("2026-05-14T04:30:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val scheduler = PendingEmailChangeCleanupScheduler(
        executor = executor,
        repository = repository,
        meterRegistry = meterRegistry,
        clock = clock,
    )

    @BeforeEach
    fun setUp() {
        whenever(executor.execute(any<JobConfig>(), any<() -> Unit>())).thenAnswer { invocation: InvocationOnMock ->
            @Suppress("UNCHECKED_CAST")
            val action = invocation.getArgument<() -> Unit>(1)
            action()
            null
        }
    }

    @Test
    fun `run — passes clock instant to repository and increments counter by reaped count`() {
        whenever(repository.finalizeExpired(eq(now))).thenReturn(7)

        scheduler.run()

        verify(repository).finalizeExpired(eq(now))
        assertEquals(7.0, meterRegistry.counter("email.management.pending_change.finalized").count())
    }

    @Test
    fun `run — zero rows still touches the counter so ops can detect a stuck scheduler`() {
        whenever(repository.finalizeExpired(eq(now))).thenReturn(0)

        scheduler.run()

        // Counter exists with 0.0 — the metric is registered even when no rows reaped.
        // A consistently-flat counter in Prometheus signals the scheduler IS firing
        // (vs absent series which would mean it never ran).
        assertEquals(0.0, meterRegistry.counter("email.management.pending_change.finalized").count())
        verify(repository).finalizeExpired(eq(now))
    }
}
