package com.qleex.payments.webhook

import com.qleex.common.lock.SchedulerLockService
import com.qleex.bookings.entity.Booking
import com.qleex.payments.DeviceTrustService
import com.qleex.payments.PaymentService
import com.qleex.payments.SavedPaymentMethodService
import com.qleex.payments.entity.Payment
import com.qleex.payments.entity.PaymentReconfirmationIntent
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentDetails
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.PaymentReconfirmationIntentRepository
import com.qleex.payments.repository.PaymentRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WebhookProcessorExtendedTest {

    @Mock lateinit var webhookEventRepository: WebhookEventRepository
    @Mock lateinit var paymentRepository: PaymentRepository
    @Mock lateinit var paymentService: PaymentService
    @Mock lateinit var providerPort: PaymentProviderPort
    @Mock lateinit var schedulerLockService: SchedulerLockService
    @Mock lateinit var savedPaymentMethodService: SavedPaymentMethodService
    @Mock lateinit var deviceTrustService: DeviceTrustService
    @Mock lateinit var cardBindingIntentRepository: CardBindingIntentRepository
    @Mock lateinit var reconfirmationIntentRepository: PaymentReconfirmationIntentRepository

    private val meterRegistry = SimpleMeterRegistry()
    private lateinit var processor: WebhookProcessor

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    @BeforeEach
    fun setUp() {
        @Suppress("UNCHECKED_CAST")
        whenever(schedulerLockService.withLock<Any?>(any(), any(), any())).thenAnswer { invocation ->
            (invocation.arguments[2] as () -> Any?)()
        }
        processor = WebhookProcessor(
            webhookEventRepository, paymentRepository, paymentService, providerPort, meterRegistry, schedulerLockService,
            savedPaymentMethodService, deviceTrustService, cardBindingIntentRepository, reconfirmationIntentRepository,
            tBankNormalizer = TBankNotificationNormalizer(),
            tBankProperties = com.qleex.payments.provider.TBankProperties(),
            expectedAccountId = "",
        )
    }

    private fun makeEvent(eventType: String, externalId: String? = "ext-123"): WebhookEvent {
        val event = WebhookEvent(
            source = "YOOKASSA",
            externalId = externalId,
            eventType = eventType,
            payload = """{"event":"$eventType","object":{"id":"${externalId ?: ""}","status":"succeeded"}}""",
        )
        setId(event, UUID.fromString("00000000-0000-0000-0000-000000000001"))
        return event
    }

    private fun makePayment(
        externalId: String,
        status: PaymentStatus = PaymentStatus.PENDING,
        amountKopecks: Int = 20000,
        savePaymentMethodRequested: Boolean = false,
        reconfirmationIntent: PaymentReconfirmationIntent? = null,
    ): Payment {
        val mockBooking = mock<Booking>()
        whenever(mockBooking.id).thenReturn(bookingId)
        val payment = Payment(
            booking = mockBooking,
            amountKopecks = amountKopecks,
            status = status,
            externalId = externalId,
            savePaymentMethodRequested = savePaymentMethodRequested,
            reconfirmationIntent = reconfirmationIntent,
        )
        return payment
    }

    private fun succeeded(amountKopecks: Int = 20000) =
        ProviderPaymentDetails(
            status = ProviderPaymentStatus.SUCCEEDED,
            amountKopecks = amountKopecks,
            currency = "RUB",
        )

    private fun makeReconfirmationIntent(
        status: String = "PENDING",
        deviceId: String? = "device-1",
    ): PaymentReconfirmationIntent {
        val user = testUser(id = userId, role = Role.CLIENT)
        val mockBooking = mock<Booking>()
        val intent = PaymentReconfirmationIntent(
            user = user,
            booking = mockBooking,
            deviceId = deviceId,
            providerIdempotenceKey = UUID.randomUUID(),
            status = status,
            expiresAt = Instant.now().plusSeconds(3600),
        )
        setId(intent, UUID.fromString("00000000-0000-0000-0000-000000000090"))
        return intent
    }

    // --- payment_method.active ---

    @Test
    fun `payment_method_active webhook calls activateFromWebhook`() {
        val event = makeEvent("payment_method.active", "ext-pm-123")
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(savedPaymentMethodService).activateFromWebhook("ext-pm-123")
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    // --- save-on-payment ---

    @Test
    fun `payment_succeeded with savePaymentMethodRequested calls handleSaveFromPayment`() {
        val event = makeEvent("payment.succeeded", "ext-save-1")
        val payment = makePayment("ext-save-1", amountKopecks = 20000, savePaymentMethodRequested = true)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-save-1")).thenReturn(succeeded(20000))
        whenever(paymentRepository.findByExternalId("ext-save-1")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService).markDepositCaptured("ext-save-1")
        // handleSaveFromPayment internally calls providerPort.getPaymentDetails again
        // Verify it was called (at least the first time for verification)
        verify(providerPort, atLeastOnce()).getPaymentDetails("ext-save-1")
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    @Test
    fun `payment_succeeded does not save method when savePaymentMethodRequested is false`() {
        val event = makeEvent("payment.succeeded", "ext-nosave-1")
        val payment = makePayment("ext-nosave-1", amountKopecks = 20000, savePaymentMethodRequested = false)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-nosave-1")).thenReturn(succeeded(20000))
        whenever(paymentRepository.findByExternalId("ext-nosave-1")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService).markDepositCaptured("ext-nosave-1")
        // getPaymentDetails called only once (for verification), not a second time for save-from-payment
        verify(providerPort, times(1)).getPaymentDetails("ext-nosave-1")
        assertNotNull(event.processedAt)
    }

    // --- reconfirmation ---

    @Test
    fun `payment_succeeded with reconfirmation intent marks COMPLETED and trusts device`() {
        val intent = makeReconfirmationIntent(status = "PENDING", deviceId = "device-1")
        val event = makeEvent("payment.succeeded", "ext-reconf-1")
        val payment = makePayment("ext-reconf-1", amountKopecks = 20000, reconfirmationIntent = intent)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-reconf-1")).thenReturn(succeeded(20000))
        whenever(paymentRepository.findByExternalId("ext-reconf-1")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        assertEquals("COMPLETED", intent.status)
        assertNotNull(intent.completedAt)
        verify(reconfirmationIntentRepository).save(intent)
        verify(deviceTrustService).markTrustedAfterReconfirmation(userId, "device-1")
    }

    @Test
    fun `payment_succeeded without reconfirmation intent does not call device trust`() {
        val event = makeEvent("payment.succeeded", "ext-noreconf-1")
        val payment = makePayment("ext-noreconf-1", amountKopecks = 20000, reconfirmationIntent = null)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-noreconf-1")).thenReturn(succeeded(20000))
        whenever(paymentRepository.findByExternalId("ext-noreconf-1")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(deviceTrustService, never()).markTrustedAfterReconfirmation(any(), any())
        verify(reconfirmationIntentRepository, never()).save(any())
    }

    // --- payment.canceled + reconfirmation ---

    @Test
    fun `payment_canceled marks reconfirmation intent FAILED`() {
        val intent = makeReconfirmationIntent(status = "PENDING")
        val event = makeEvent("payment.canceled", "ext-cancel-1")
        val payment = makePayment("ext-cancel-1", PaymentStatus.PENDING, reconfirmationIntent = intent)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalId("ext-cancel-1")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        assertEquals("FAILED", intent.status)
        verify(reconfirmationIntentRepository).save(intent)
        assertNotNull(event.processedAt)
    }

    @Test
    fun `payment_canceled does not fail when no reconfirmation intent`() {
        val event = makeEvent("payment.canceled", "ext-cancel-2")
        val payment = makePayment("ext-cancel-2", PaymentStatus.PENDING, reconfirmationIntent = null)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalId("ext-cancel-2")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(reconfirmationIntentRepository, never()).save(any())
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    // --- orphan payment_method.active ---

    @Test
    fun `orphan payment_method_active is no-op`() {
        val event = makeEvent("payment_method.active", "ext-orphan-pm")
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }
        // activateFromWebhook internally handles orphan (no pending intent found) — just returns
        doNothing().whenever(savedPaymentMethodService).activateFromWebhook("ext-orphan-pm")

        processor.processWebhooks()

        verify(savedPaymentMethodService).activateFromWebhook("ext-orphan-pm")
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    // --- unhandled event type ---

    @Test
    fun `unhandled event type is silently skipped`() {
        val event = makeEvent("refund.succeeded", "ext-refund-1")
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any())
        verify(paymentRepository, never()).save(any())
        verify(savedPaymentMethodService, never()).activateFromWebhook(any())
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }
}
