package com.qleex.payments

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class SchedulerTests {

    @Mock lateinit var savedPaymentMethodService: SavedPaymentMethodService
    @Mock lateinit var paymentService: PaymentService
    @Mock lateinit var deviceTrustService: DeviceTrustService
    @Mock lateinit var executor: ScheduledJobExecutor

    // --- BindingExpirationScheduler ---

    private fun stubExecutor() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
    }

    @Test
    fun `BindingExpirationScheduler calls expireBindingIntents`() {
        stubExecutor()
        val scheduler = BindingExpirationScheduler(savedPaymentMethodService, executor)

        scheduler.expireBindingIntents()

        verify(savedPaymentMethodService).expireBindingIntents()
    }

    @Test
    fun `BindingExpirationScheduler delegates exception handling to executor`() {
        whenever(savedPaymentMethodService.expireBindingIntents()).thenThrow(RuntimeException("DB down"))
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            try { work.invoke() } catch (_: Exception) { }
            JobResult.Failed(RuntimeException("DB down"))
        }
        val scheduler = BindingExpirationScheduler(savedPaymentMethodService, executor)

        scheduler.expireBindingIntents() // executor handles exceptions
    }

    // --- ReconfirmationExpirationScheduler ---

    @Test
    fun `ReconfirmationExpirationScheduler expires pending intents`() {
        stubExecutor()
        whenever(paymentService.expireReconfirmationIntents()).thenReturn(1)

        val scheduler = ReconfirmationExpirationScheduler(paymentService, executor)

        scheduler.expireReconfirmationIntents()

        verify(paymentService).expireReconfirmationIntents()
    }

    @Test
    fun `ReconfirmationExpirationScheduler delegates exception handling to executor`() {
        whenever(paymentService.expireReconfirmationIntents()).thenThrow(RuntimeException("DB down"))
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            try { work.invoke() } catch (_: Exception) { }
            JobResult.Failed(RuntimeException("DB down"))
        }

        val scheduler = ReconfirmationExpirationScheduler(paymentService, executor)

        scheduler.expireReconfirmationIntents() // executor handles exceptions
    }

    // --- DeviceTrustExpirationScheduler ---

    @Test
    fun `DeviceTrustExpirationScheduler calls expireDevices`() {
        stubExecutor()
        val scheduler = DeviceTrustExpirationScheduler(deviceTrustService, executor)

        scheduler.expireDevices()

        verify(deviceTrustService).expireDevices()
    }

    @Test
    fun `DeviceTrustExpirationScheduler delegates exception handling to executor`() {
        whenever(deviceTrustService.expireDevices()).thenThrow(RuntimeException("DB down"))
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            try { work.invoke() } catch (_: Exception) { }
            JobResult.Failed(RuntimeException("DB down"))
        }
        val scheduler = DeviceTrustExpirationScheduler(deviceTrustService, executor)

        scheduler.expireDevices() // executor handles exceptions
    }
}
