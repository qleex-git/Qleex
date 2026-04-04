package com.qleex.payments.payout

import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class PayoutSchedulerTest {

    @Mock lateinit var payoutService: PayoutService

    @Mock lateinit var executor: ScheduledJobExecutor

    private val properties = PayoutProperties(enabled = true, batchSize = 50)

    private fun stubExecutor() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
    }

    @Test
    fun `processEligible acquires lock and runs service`() {
        stubExecutor()

        val scheduler = PayoutScheduler(payoutService, executor, properties)
        scheduler.processEligible()

        verify(payoutService).createPendingPayouts()
        verify(payoutService).processEligiblePayouts(50)
    }

    @Test
    fun `processEligible skips when lock is busy`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        val scheduler = PayoutScheduler(payoutService, executor, properties)
        scheduler.processEligible()

        verify(payoutService, never()).createPendingPayouts()
        verify(payoutService, never()).processEligiblePayouts(any())
    }

    @Test
    fun `reconcile acquires lock and runs reconciliation`() {
        stubExecutor()

        val reconcileScheduler = PayoutReconcileScheduler(payoutService, executor)
        reconcileScheduler.reconcile()

        verify(payoutService).reconcileProcessingPayouts()
    }

    @Test
    fun `reconcile skips when lock is busy`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        val reconcileScheduler = PayoutReconcileScheduler(payoutService, executor)
        reconcileScheduler.reconcile()

        verify(payoutService, never()).reconcileProcessingPayouts()
    }
}
