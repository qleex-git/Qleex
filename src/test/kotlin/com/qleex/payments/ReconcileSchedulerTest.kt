package com.qleex.payments

import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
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
class ReconcileSchedulerTest {

    @Mock lateinit var reconciliationService: PaymentReconciliationService

    @Mock lateinit var executor: ScheduledJobExecutor

    private lateinit var scheduler: ReconcileScheduler

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = ReconcileScheduler(reconciliationService, executor)
    }

    @Test
    fun `reconcile delegates to reconciliation service`() {
        whenever(reconciliationService.reconcileStalePayments()).thenReturn(ReconcileSummary(5, 2, 1))

        scheduler.reconcile()

        verify(reconciliationService).reconcileStalePayments()
    }

    @Test
    fun `reconcile skips when lock not acquired`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        scheduler.reconcile()

        verify(reconciliationService, never()).reconcileStalePayments()
    }
}
