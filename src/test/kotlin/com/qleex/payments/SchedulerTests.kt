package com.qleex.payments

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

    private val meterRegistry = SimpleMeterRegistry()

    // --- BindingExpirationScheduler ---

    @Test
    fun `BindingExpirationScheduler calls expireBindingIntents`() {
        val scheduler = BindingExpirationScheduler(savedPaymentMethodService, meterRegistry)

        scheduler.expireBindingIntents()

        verify(savedPaymentMethodService).expireBindingIntents()
    }

    @Test
    fun `BindingExpirationScheduler handles exception gracefully`() {
        whenever(savedPaymentMethodService.expireBindingIntents()).thenThrow(RuntimeException("DB down"))
        val scheduler = BindingExpirationScheduler(savedPaymentMethodService, meterRegistry)

        scheduler.expireBindingIntents() // should not propagate
    }

    // --- ReconfirmationExpirationScheduler ---

    @Test
    fun `ReconfirmationExpirationScheduler expires pending intents`() {
        val intent = mock<PaymentReconfirmationIntent>()
        whenever(intent.id).thenReturn(UUID.randomUUID())
        whenever(reconfirmationIntentRepository.findExpiredPendingIntents(any())).thenReturn(listOf(intent))

        val scheduler = ReconfirmationExpirationScheduler(reconfirmationIntentRepository, meterRegistry)

        scheduler.expireReconfirmationIntents()

        verify(intent).status = "EXPIRED"
        verify(reconfirmationIntentRepository).save(intent)
    }

    @Test
    fun `ReconfirmationExpirationScheduler handles exception gracefully`() {
        whenever(reconfirmationIntentRepository.findExpiredPendingIntents(any()))
            .thenThrow(RuntimeException("DB down"))

        val scheduler = ReconfirmationExpirationScheduler(reconfirmationIntentRepository, meterRegistry)

        scheduler.expireReconfirmationIntents() // should not propagate
    }

    // --- DeviceTrustExpirationScheduler ---

    @Test
    fun `DeviceTrustExpirationScheduler calls expireDevices`() {
        val scheduler = DeviceTrustExpirationScheduler(deviceTrustService, meterRegistry)

        scheduler.expireDevices()

        verify(deviceTrustService).expireDevices()
    }

    @Test
    fun `DeviceTrustExpirationScheduler handles exception gracefully`() {
        whenever(deviceTrustService.expireDevices()).thenThrow(RuntimeException("DB down"))
        val scheduler = DeviceTrustExpirationScheduler(deviceTrustService, meterRegistry)

        scheduler.expireDevices() // should not propagate
    }
}
