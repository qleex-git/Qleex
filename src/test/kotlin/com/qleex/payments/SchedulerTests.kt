package com.qleex.payments

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.entity.PaymentReconfirmationIntent
import com.qleex.payments.repository.PaymentReconfirmationIntentRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class SchedulerTests {

    @Mock lateinit var savedPaymentMethodService: SavedPaymentMethodService
    @Mock lateinit var reconfirmationIntentRepository: PaymentReconfirmationIntentRepository
    @Mock lateinit var deviceTrustService: DeviceTrustService
    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()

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
        val intent = mock<PaymentReconfirmationIntent>()
        whenever(intent.id).thenReturn(UUID.randomUUID())
        whenever(reconfirmationIntentRepository.findExpiredPendingIntents(any())).thenReturn(listOf(intent))

        val scheduler = ReconfirmationExpirationScheduler(reconfirmationIntentRepository, meterRegistry, executor)

        scheduler.expireReconfirmationIntents()

        verify(intent).status = "EXPIRED"
        verify(reconfirmationIntentRepository).save(intent)
    }

    @Test
    fun `ReconfirmationExpirationScheduler delegates exception handling to executor`() {
        whenever(reconfirmationIntentRepository.findExpiredPendingIntents(any()))
            .thenThrow(RuntimeException("DB down"))
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            try { work.invoke() } catch (_: Exception) { }
            JobResult.Failed(RuntimeException("DB down"))
        }

        val scheduler = ReconfirmationExpirationScheduler(reconfirmationIntentRepository, meterRegistry, executor)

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
