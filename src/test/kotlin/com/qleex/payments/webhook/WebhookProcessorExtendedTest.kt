package com.qleex.payments.webhook

import com.qleex.bookings.entity.Booking
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.DeviceTrustService
import com.qleex.payments.PaymentService
import com.qleex.payments.SavedPaymentMethodService
import com.qleex.payments.entity.Payment
import com.qleex.payments.entity.PaymentReconfirmationIntent
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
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

    @Mock lateinit var executor: ScheduledJobExecutor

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
            clock = java.time.Clock.systemUTC(),
            transactionManager = txManager,
        )
    }

    private fun makeEvent(eventType: String, externalId: String? = "ext-123"): WebhookEvent {
        val event = WebhookEvent(
            source = "TBANK",
            externalId = externalId,
            eventType = eventType,
            payload = """{"PaymentId":${externalId?.toLongOrNull() ?: 123},"Status":"CONFIRMED","Success":true,"Amount":20000}""",
        )
        setId(event, UUID.fromString("00000000-0000-0000-0000-000000000001"))
        return event
    }

    private fun makePayment(
        externalId: String,
        status: PaymentStatus = PaymentStatus.PENDING,
        amountKopecks: Long = 20000L,
        savePaymentMethodRequested: Boolean = false,
        reconfirmationIntent: PaymentReconfirmationIntent? = null,
    ): Payment {
        val mockBooking = mock<Booking>()
        whenever(mockBooking.id).thenReturn(bookingId)
        return Payment(
            booking = mockBooking,
            amountKopecks = amountKopecks,
            status = status,
            externalId = externalId,
            savePaymentMethodRequested = savePaymentMethodRequested,
            reconfirmationIntent = reconfirmationIntent,
        )
    }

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

    // --- tbank.confirmed + reconfirmation ---

    @Test
    fun `tbank confirmed with reconfirmation intent marks COMPLETED and trusts device`() {
        val intent = makeReconfirmationIntent(status = "PENDING", deviceId = "device-1")
        val event = makeEvent("tbank.confirmed", "ext-reconf-1")
        val payment = makePayment("ext-reconf-1", amountKopecks = 20000, reconfirmationIntent = intent)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-reconf-1")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        assertEquals("COMPLETED", intent.status)
        assertNotNull(intent.completedAt)
        verify(reconfirmationIntentRepository).save(intent)
        verify(deviceTrustService).markTrustedAfterReconfirmation(userId, "device-1")
    }

    @Test
    fun `tbank confirmed without reconfirmation intent does not call device trust`() {
        val event = makeEvent("tbank.confirmed", "ext-noreconf-1")
        val payment = makePayment("ext-noreconf-1", amountKopecks = 20000, reconfirmationIntent = null)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-noreconf-1")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(deviceTrustService, never()).markTrustedAfterReconfirmation(any(), any())
        verify(reconfirmationIntentRepository, never()).save(any())
    }

    // --- tbank.canceled + reconfirmation ---

    @Test
    fun `tbank canceled marks reconfirmation intent FAILED`() {
        val intent = makeReconfirmationIntent(status = "PENDING")
        val event = makeEvent("tbank.canceled", "ext-cancel-1")
        val payment = makePayment("ext-cancel-1", PaymentStatus.PENDING, reconfirmationIntent = intent)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-cancel-1")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        assertEquals("FAILED", intent.status)
        verify(reconfirmationIntentRepository).save(intent)
        assertNotNull(event.processedAt)
    }

    @Test
    fun `tbank canceled does not fail when no reconfirmation intent`() {
        val event = makeEvent("tbank.canceled", "ext-cancel-2")
        val payment = makePayment("ext-cancel-2", PaymentStatus.PENDING, reconfirmationIntent = null)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-cancel-2")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(reconfirmationIntentRepository, never()).save(any())
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }

    // --- Unhandled T-Bank event type ---

    @Test
    fun `unhandled tbank event type persists raw status`() {
        val event = makeEvent("tbank.form_showed", "ext-form-1")
        val payment = makePayment("ext-form-1", PaymentStatus.PENDING)
        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-form-1")).thenReturn(payment)
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any())).thenAnswer { it.arguments[0] }

        processor.processWebhooks()

        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
        verify(paymentRepository).save(payment) // persists raw status
        assertNotNull(event.processedAt)
        assertNull(event.error)
    }
}
