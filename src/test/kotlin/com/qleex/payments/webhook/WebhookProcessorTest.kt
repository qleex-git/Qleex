package com.qleex.payments.webhook

import com.qleex.bookings.entity.Booking
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.DeviceTrustService
import com.qleex.payments.PaymentService
import com.qleex.payments.SavedPaymentMethodService
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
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
import java.time.Clock
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WebhookProcessorTest {

    @Mock lateinit var webhookEventRepository: WebhookEventRepository

    @Mock lateinit var paymentRepository: PaymentRepository

    @Mock lateinit var paymentService: PaymentService

    @Mock lateinit var providerPort: PaymentProviderPort

    @Mock lateinit var executor: ScheduledJobExecutor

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
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        val txManager = mock<org.springframework.transaction.PlatformTransactionManager>()
        whenever(txManager.getTransaction(any())).thenReturn(mock())
        processor = WebhookProcessor(
            webhookEventRepository, paymentRepository, paymentService, providerPort, meterRegistry, executor,
            savedPaymentMethodService, deviceTrustService, cardBindingIntentRepository, reconfirmationIntentRepository,
            tBankNormalizer = TBankNotificationNormalizer(io.micrometer.core.instrument.simple.SimpleMeterRegistry()),
            tBankProperties = com.qleex.payments.provider.TBankProperties(),
            refundRepository = mock(),
            clock = Clock.systemUTC(),
            transactionManager = txManager,
        )
    }

    private fun makePayment(externalId: String, status: PaymentStatus = PaymentStatus.PENDING, amountKopecks: Long = 20000L): Payment {
        val mockBooking = mock<Booking>()
        whenever(mockBooking.id).thenReturn(bookingId)
        return Payment(booking = mockBooking, amountKopecks = amountKopecks, status = status, externalId = externalId)
    }

    private fun makeEvent(source: String, eventType: String, externalId: String? = "ext-123"): WebhookEvent {
        val event = WebhookEvent(
            source = source,
            externalId = externalId,
            eventType = eventType,
            payload = """{"PaymentId":${externalId?.toLongOrNull() ?: 123},"Status":"CONFIRMED","Success":true,"Amount":20000,"OrderId":"${UUID.randomUUID()}","Token":"abc"}""",
        )
        setId(event, UUID.fromString("00000000-0000-0000-0000-000000000001"))
        return event
    }

    // --- T-Bank: tbank.confirmed (one-stage capture) ---

    @Test
    fun `tbank confirmed marks payment CAPTURED via one-stage flow`() {
        val event = makeEvent("TBANK", "tbank.confirmed", "ext-123")
        val payment = makePayment("ext-123", PaymentStatus.PENDING, amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-123")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService).markDepositCaptured(eq("ext-123"), anyOrNull())
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    @Test
    fun `tbank confirmed is no-op for already CAPTURED payment`() {
        val event = makeEvent("TBANK", "tbank.confirmed", "ext-123")
        val payment = makePayment("ext-123", PaymentStatus.CAPTURED, amountKopecks = 20000)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-123")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
        assertNotNull(event.processedAt)
    }

    // --- T-Bank: tbank.authorized ---

    @Test
    fun `tbank authorized marks payment AUTHORIZED`() {
        val event = makeEvent("TBANK", "tbank.authorized", "ext-123")
        val payment = makePayment("ext-123", PaymentStatus.PENDING)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-123")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        assertEquals(PaymentStatus.AUTHORIZED, payment.status)
        verify(paymentRepository).save(payment)
        assertNotNull(event.processedAt)
    }

    // --- T-Bank: tbank.canceled ---

    @Test
    fun `tbank canceled marks payment CANCELED`() {
        val event = makeEvent("TBANK", "tbank.canceled", "ext-456")
        val payment = makePayment("ext-456", PaymentStatus.PENDING)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-456")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        assertEquals(PaymentStatus.CANCELED, payment.status)
        verify(paymentRepository).save(argThat<Payment> { status == PaymentStatus.CANCELED })
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    @Test
    fun `tbank canceled skips if payment already CAPTURED`() {
        val event = makeEvent("TBANK", "tbank.canceled", "ext-456")
        val payment = makePayment("ext-456", PaymentStatus.CAPTURED)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-456")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        // Status should remain CAPTURED — only raw status persisted
        assertEquals(PaymentStatus.CAPTURED, payment.status)
        assertNotNull(event.processedAt)
    }

    // --- Unsupported source ---

    @Test
    fun `unsupported source logs warning and increments metric`() {
        val event = makeEvent("UNKNOWN", "some.event", "ext-789")
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
        assertNotNull(event.processedAt)
        assertEquals(1.0, meterRegistry.counter("webhook.unsupported_source", "source", "UNKNOWN").count(), 0.01)
    }

    // --- Edge cases ---

    @Test
    fun `event with null externalId - skipped gracefully`() {
        val event = makeEvent("TBANK", "tbank.confirmed", externalId = null)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
        assertNotNull(event.processedAt)
    }

    @Test
    fun `provider exception - schedules retry and next event still processed`() {
        val event1 = makeEvent("TBANK", "tbank.confirmed", "ext-fail").also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000001"))
        }
        val event2 = makeEvent("TBANK", "tbank.confirmed", "ext-ok").also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000002"))
        }
        val payment2 = makePayment("ext-ok", PaymentStatus.PENDING, amountKopecks = 20000)

        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event1, event2))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-fail")).thenThrow(RuntimeException("Provider down"))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-ok")).thenReturn(payment2)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        // event1: retry scheduled (attempt 1/5)
        assertNull(event1.processedAt)
        assertEquals(1, event1.attempts)
        assertNotNull(event1.nextRetryAt)
        assertNotNull(event1.error)
        assertTrue(event1.error!!.contains("Provider down"))

        // event2: processed successfully
        verify(paymentService).markDepositCaptured(eq("ext-ok"), anyOrNull())
        assertNotNull(event2.processedAt)
        assertNull(event2.error)
    }

    @Test
    fun `dead-letter after MAX_ATTEMPTS`() {
        val event = makeEvent("TBANK", "tbank.confirmed", "ext-fail").also {
            it.attempts = WebhookProcessor.MAX_ATTEMPTS - 1
        }
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-fail")).thenThrow(RuntimeException("Persistent failure"))
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        assertNotNull(event.processedAt)
        assertEquals(WebhookProcessor.MAX_ATTEMPTS, event.attempts)
        assertNull(event.nextRetryAt)
    }

    @Test
    fun `processWebhooks does nothing when no ready events`() {
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(emptyList())

        processor.processWebhooks()

        verify(providerPort, never()).getPaymentDetails(any())
        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
    }

    @Test
    fun `skips when lock not acquired`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        processor.processWebhooks()

        verify(webhookEventRepository, never()).findReadyForProcessing(any())
    }
}
