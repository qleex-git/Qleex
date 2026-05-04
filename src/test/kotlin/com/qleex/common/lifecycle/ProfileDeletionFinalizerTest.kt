package com.qleex.common.lifecycle

import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.MasterProfileLifecycleService
import com.qleex.salons.SalonLifecycleService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class ProfileDeletionFinalizerTest {

    @Mock lateinit var masterProfileLifecycleService: MasterProfileLifecycleService

    @Mock lateinit var salonLifecycleService: SalonLifecycleService

    @Mock lateinit var executor: ScheduledJobExecutor

    private lateinit var finalizer: ProfileDeletionFinalizer

    @BeforeEach
    fun setUp() {
        // Run the executor's work block synchronously — the per-service
        // try/catch is what's under test; the executor is plumbing.
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        finalizer = ProfileDeletionFinalizer(
            masterProfileLifecycleService,
            salonLifecycleService,
            executor,
            io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
        )
    }

    @Test
    fun `finalizeExpiredDeletions runs both lifecycle services`() {
        finalizer.finalizeExpiredDeletions()

        verify(masterProfileLifecycleService).finalizeExpiredDeletions()
        verify(salonLifecycleService).finalizeExpiredDeletions()
    }

    @Test
    fun `salon lifecycle still runs when master lifecycle throws`() {
        whenever(masterProfileLifecycleService.finalizeExpiredDeletions()).thenThrow(RuntimeException("boom"))

        finalizer.finalizeExpiredDeletions()

        // Salon path should still be reached despite master path throwing
        verify(salonLifecycleService).finalizeExpiredDeletions()
    }

    @Test
    fun `master lifecycle still runs when salon lifecycle throws`() {
        whenever(salonLifecycleService.finalizeExpiredDeletions()).thenThrow(RuntimeException("boom"))

        // Should not propagate
        finalizer.finalizeExpiredDeletions()

        verify(masterProfileLifecycleService).finalizeExpiredDeletions()
    }

    @Test
    fun `does not propagate exceptions from either service`() {
        whenever(masterProfileLifecycleService.finalizeExpiredDeletions()).thenThrow(RuntimeException("a"))
        whenever(salonLifecycleService.finalizeExpiredDeletions()).thenThrow(RuntimeException("b"))

        // No assertion needed beyond not throwing
        finalizer.finalizeExpiredDeletions()
    }
}
