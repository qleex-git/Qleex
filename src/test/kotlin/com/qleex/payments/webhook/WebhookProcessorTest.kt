package com.qleex.payments.webhook

import com.qleex.common.lock.SchedulerLockService
import com.qleex.bookings.entity.Booking
import com.qleex.payments.DeviceTrustService
import com.qleex.payments.PaymentService
import com.qleex.payments.SavedPaymentMethodService
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentDetails
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.PaymentReconfirmationIntentRepository
import com.qleex.payments.repository.PaymentRepository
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
class WebhookProcessorTest {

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

    private fun processorWithShopId(shopId: String) = WebhookProcessor(
        webhookEventRepository, paymentRepository, paymentService, providerPort, meterRegistry, schedulerLockService,
        savedPaymentMethodService, deviceTrustService, cardBindingIntentRepository, reconfirmationIntentRepository,
        tBankNormalizer = TBankNotificationNormalizer(),
        tBankProperties = com.qleex.payments.provider.TBankProperties(),
        expectedAccountId = shopId,
    )

    private fun makePayment(externalId: String, status: PaymentStatus = PaymentStatus.PENDING, amountKopecks: Int = 20000): Payment {
        val mockBooking = mock<Booking>()
        whenever(mockBooking.id).thenReturn(bookingId)
        return Payment(booking = mockBooking, amountKopecks = amountKopecks, status = status, externalId = externalId)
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

    private fun succeeded(amountKopecks: Int = 20000, bookingIdStr: String? = null, recipientAccountId: String? = null) =
        ProviderPaymentDetails(
            status = ProviderPaymentStatus.SUCCEEDED,
            amountKopecks = amountKopecks,
            currency = "RUB",
            metadata = if (bookingIdStr != null) mapOf("booking_id" to bookingIdStr) else emptyMap(),
            recipientAccountId = recipientAccountId,
        )

    private fun pending() =
        ProviderPaymentDetails(ProviderPaymentStatus.PENDING, 0, "RUB")

    // --- payment.succeeded ---

    @Test
    fun `payment succeeded - verifies via API and marks CAPTURED`() {
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(succeeded(20000))
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(providerPort).getPaymentDetails("ext-123")
        verify(paymentService).markDepositCaptured("ext-123")
        assertNotNull(event.processedAt)
        assertNull(event.error)
        assertEquals(0, event.attempts)
    }

    @Test
    fun `payment succeeded - does not capture if provider returns non-SUCCEEDED`() {
        val event = makeEvent("payment.succeeded", "ext-123")
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(pending())
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any())
        assertNotNull(event.processedAt)
    }

    @Test
    fun `payment succeeded - amount mismatch dead-letters immediately`() {
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(succeeded(15000))
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any())
        assertNotNull(event.processedAt)
        assertEquals(WebhookProcessor.MAX_ATTEMPTS, event.attempts)
        assertNull(event.nextRetryAt)
        assertNotNull(event.error)
        assertEquals(1.0, meterRegistry.counter("webhook.permanent_failure").count(), 0.01)
    }

    @Test
    fun `payment succeeded - currency mismatch dead-letters immediately`() {
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            ProviderPaymentDetails(ProviderPaymentStatus.SUCCEEDED, 20000, "USD")
        )
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any())
        assertNotNull(event.processedAt)
        assertEquals(WebhookProcessor.MAX_ATTEMPTS, event.attempts)
        assertNull(event.nextRetryAt)
        assertNotNull(event.error)
        assertTrue(event.error!!.contains("currency", ignoreCase = true))
        assertEquals(1.0, meterRegistry.counter("webhook.permanent_failure").count(), 0.01)
    }

    @Test
    fun `payment succeeded - booking_id metadata mismatch dead-letters immediately`() {
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            succeeded(20000, bookingIdStr = "00000000-0000-0000-0000-000000000099")
        )
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any())
        assertNotNull(event.processedAt)
        assertEquals(WebhookProcessor.MAX_ATTEMPTS, event.attempts)
        assertNull(event.nextRetryAt)
        assertNotNull(event.error)
        assertTrue(event.error!!.contains("booking_id", ignoreCase = true))
        assertEquals(1.0, meterRegistry.counter("webhook.permanent_failure").count(), 0.01)
    }

    @Test
    fun `payment succeeded - matching booking_id in metadata allows CAPTURE`() {
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            succeeded(20000, bookingIdStr = bookingId.toString())
        )
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService).markDepositCaptured("ext-123")
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    @Test
    fun `payment succeeded - STUB sentinel (amountKopecks=0) skips amount check`() {
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            ProviderPaymentDetails(ProviderPaymentStatus.SUCCEEDED, 0, "RUB", emptyMap())
        )
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService).markDepositCaptured("ext-123")
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    // --- payment.canceled ---

    @Test
    fun `payment canceled - marks payment CANCELED`() {
        val event = makeEvent("payment.canceled", "ext-456")
        val payment = makePayment("ext-456", PaymentStatus.PENDING)

        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalId("ext-456")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentRepository).save(argThat<Payment> { status == PaymentStatus.CANCELED })
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    @Test
    fun `payment canceled - skips if payment already CAPTURED`() {
        val event = makeEvent("payment.canceled", "ext-456")
        val payment = makePayment("ext-456", PaymentStatus.CAPTURED)

        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalId("ext-456")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentRepository, never()).save(any())
        assertNotNull(event.processedAt)
    }

    // --- edge cases ---

    @Test
    fun `unknown event type - marks processedAt without error`() {
        val event = makeEvent("payment.waiting_for_capture", "ext-789")
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any())
        verify(paymentRepository, never()).save(any())
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    @Test
    fun `event with null externalId - skipped gracefully`() {
        val event = makeEvent("payment.succeeded", externalId = null)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(providerPort, never()).getPaymentDetails(any())
        verify(paymentService, never()).markDepositCaptured(any())
        assertNotNull(event.processedAt)
    }

    @Test
    fun `provider exception - schedules retry and next event still processed`() {
        val event1 = makeEvent("payment.succeeded", "ext-fail").also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000001"))
        }
        val event2 = makeEvent("payment.succeeded", "ext-ok").also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000002"))
        }
        val payment2 = makePayment("ext-ok", amountKopecks = 20000)

        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event1, event2))
        whenever(providerPort.getPaymentDetails("ext-fail")).thenThrow(RuntimeException("Provider down"))
        whenever(providerPort.getPaymentDetails("ext-ok")).thenReturn(succeeded(20000))
        whenever(paymentRepository.findByExternalId("ext-ok")).thenReturn(payment2)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        // event1: retry scheduled (attempt 1/5)
        assertNull(event1.processedAt)
        assertEquals(1, event1.attempts)
        assertNotNull(event1.nextRetryAt)
        assertNotNull(event1.error)
        assertTrue(event1.error!!.contains("Provider down"))

        // event2: processed successfully
        verify(paymentService).markDepositCaptured("ext-ok")
        assertNotNull(event2.processedAt)
        assertNull(event2.error)
    }

    @Test
    fun `dead-letter after MAX_ATTEMPTS`() {
        val event = makeEvent("payment.succeeded", "ext-fail").also {
            it.attempts = WebhookProcessor.MAX_ATTEMPTS - 1  // next failure = MAX_ATTEMPTS
        }
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-fail")).thenThrow(RuntimeException("Persistent failure"))
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        // Dead-letter: processedAt set, no more retries
        assertNotNull(event.processedAt)
        assertEquals(WebhookProcessor.MAX_ATTEMPTS, event.attempts)
        assertNull(event.nextRetryAt)  // not updated when dead-lettered
    }

    @Test
    fun `processWebhooks does nothing when no ready events`() {
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(emptyList())

        processor.processWebhooks()

        verify(providerPort, never()).getPaymentDetails(any())
        verify(paymentService, never()).markDepositCaptured(any())
    }

    @Test
    fun `skips when lock not acquired`() {
        whenever(schedulerLockService.withLock<Any?>(any(), any(), any())).thenReturn(null)

        processor.processWebhooks()

        verify(webhookEventRepository, never()).findReadyForProcessing(any())
    }

    // --- Task 4: recipient account verification ---

    @Test
    fun `payment succeeded - recipient account mismatch dead-letters immediately`() {
        val proc = processorWithShopId("shop-12345")
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            succeeded(20000, recipientAccountId = "shop-WRONG")
        )
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        proc.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any())
        assertNotNull(event.processedAt)
        assertEquals(WebhookProcessor.MAX_ATTEMPTS, event.attempts)
        assertNotNull(event.error)
        assertTrue(event.error!!.contains("Recipient account mismatch", ignoreCase = true))
        assertEquals(1.0, meterRegistry.counter("webhook.permanent_failure").count(), 0.01)
    }

    @Test
    fun `payment succeeded - skips recipient check when expectedAccountId is blank (STUB mode)`() {
        // processor with expectedAccountId="" → check disabled
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            succeeded(20000, recipientAccountId = "any-shop-id")
        )
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService).markDepositCaptured("ext-123")
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    @Test
    fun `payment succeeded - skips recipient check when recipientAccountId is null in response`() {
        val proc = processorWithShopId("shop-12345")
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            succeeded(20000, recipientAccountId = null) // provider didn't return recipient.account_id
        )
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        proc.processWebhooks()

        verify(paymentService).markDepositCaptured("ext-123")
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    @Test
    fun `payment succeeded - matching recipient account id allows CAPTURE`() {
        val proc = processorWithShopId("shop-12345")
        val event = makeEvent("payment.succeeded", "ext-123")
        val payment = makePayment("ext-123", amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            succeeded(20000, recipientAccountId = "shop-12345")
        )
        whenever(paymentRepository.findByExternalId("ext-123")).thenReturn(payment)
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        proc.processWebhooks()

        verify(paymentService).markDepositCaptured("ext-123")
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }
}
