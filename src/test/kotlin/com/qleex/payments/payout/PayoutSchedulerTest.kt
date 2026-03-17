package com.qleex.payments.payout

import com.qleex.common.lock.SchedulerLockService
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class PayoutSchedulerTest {

    @Mock lateinit var payoutService: PayoutService
    @Mock lateinit var schedulerLockService: SchedulerLockService

    private val properties = PayoutProperties(enabled = true, batchSize = 50)

    @Test
    fun `processEligible acquires lock and runs service`() {
        whenever(schedulerLockService.withLock<Unit>(any(), any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            (it.arguments[2] as () -> Unit).invoke()
        }

        val scheduler = PayoutScheduler(payoutService, schedulerLockService, properties)
        scheduler.processEligible()

        verify(payoutService).createPendingPayouts()
        verify(payoutService).processEligiblePayouts(50)
    }

    @Test
    fun `processEligible skips when lock is busy`() {
        whenever(schedulerLockService.withLock<Unit>(any(), any(), any())).thenReturn(null)

        val scheduler = PayoutScheduler(payoutService, schedulerLockService, properties)
        scheduler.processEligible()

        verify(payoutService, never()).createPendingPayouts()
        verify(payoutService, never()).processEligiblePayouts(any())
    }

    @Test
    fun `reconcile acquires lock and runs reconciliation`() {
        whenever(schedulerLockService.withLock<Unit>(any(), any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            (it.arguments[2] as () -> Unit).invoke()
        }

        val reconcileScheduler = PayoutReconcileScheduler(payoutService, schedulerLockService)
        reconcileScheduler.reconcile()

        verify(payoutService).reconcileProcessingPayouts()
    }

    @Test
    fun `reconcile skips when lock is busy`() {
        whenever(schedulerLockService.withLock<Unit>(any(), any(), any())).thenReturn(null)

        val reconcileScheduler = PayoutReconcileScheduler(payoutService, schedulerLockService)
        reconcileScheduler.reconcile()

        verify(payoutService, never()).reconcileProcessingPayouts()
    }
}
