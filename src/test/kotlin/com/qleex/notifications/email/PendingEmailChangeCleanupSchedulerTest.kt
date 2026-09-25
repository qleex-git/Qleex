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
 *  - `…cleanup.runs` +1 on EVERY run (liveness — a quiet day must not look dead);
 *  - `…finalized` incremented by the reaped row count (volume only).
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
    fun `run — a quiet run with zero rows still proves liveness via the runs counter`() {
        whenever(repository.finalizeExpired(eq(now))).thenReturn(0)

        scheduler.run()

        // increment(0.0) does not move a counter — `finalized` alone cannot tell a
        // quiet day from a dead scheduler. `runs` can.
        assertEquals(1.0, meterRegistry.counter("email.management.pending_change.cleanup.runs").count())
        assertEquals(0.0, meterRegistry.counter("email.management.pending_change.finalized").count())
        verify(repository).finalizeExpired(eq(now))
    }
}
