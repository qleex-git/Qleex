package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.CaptureMode
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.PaymentReconfirmationIntentRepository
import com.qleex.payments.repository.PaymentRepository
import com.qleex.payments.webhook.*
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class PaymentFlowV2Batch6Test {

    // --- WebhookProcessor tests ---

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

    private val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT)
    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val paymentId = UUID.fromString("00000000-0000-0000-0000-000000000050")

    private fun testBooking(status: BookingStatus = BookingStatus.CONFIRMED): Booking {
        val master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId).apply {
            platformFeePercent = BigDecimal.ZERO
        }
        val service = MasterTestFixtures.masterService(master = master, id = serviceId)
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = status,
            servicePriceSnapshotKopecks = 200000,
            depositPercentSnapshot = 20,
        )
        TestIdHelper.setId(booking, bookingId)
        return booking
    }

    private fun testPayment(
        booking: Booking,
        status: PaymentStatus = PaymentStatus.PENDING,
        captureMode: CaptureMode? = CaptureMode.TWO_STAGE,
        holdExpiresAt: Instant? = null,
    ): Payment {
        val payment = Payment(
            booking = booking,
            amountKopecks = 200000,
            status = status,
            captureMode = captureMode,
            holdExpiresAt = holdExpiresAt,
        )
        payment.externalId = "ext-123"
        TestIdHelper.setId(payment, paymentId)
        return payment
    }

    private lateinit var webhookProcessor: WebhookProcessor

    @BeforeEach
    fun setUp() {
        val transactionManager = org.mockito.Mockito.mock(org.springframework.transaction.PlatformTransactionManager::class.java)
        org.mockito.Mockito.lenient().`when`(transactionManager.getTransaction(org.mockito.kotlin.any())).thenReturn(org.mockito.Mockito.mock(org.springframework.transaction.TransactionStatus::class.java))
        webhookProcessor = WebhookProcessor(
            webhookEventRepository,
            paymentRepository,
            paymentService,
            providerPort,
            meterRegistry,
            executor,
            savedPaymentMethodService,
            deviceTrustService,
            cardBindingIntentRepository,
            reconfirmationIntentRepository,
            tBankNormalizer = com.qleex.payments.webhook.TBankNotificationNormalizer(io.micrometer.core.instrument.simple.SimpleMeterRegistry()),
            tBankProperties = com.qleex.payments.provider.TBankProperties(),
            refundRepository = mock(),
            clock = java.time.Clock.systemUTC(),
            transactionManager = transactionManager,
        )
    }

    // --- Webhook: tbank.authorized ---

    @Test
    fun `webhook tbank authorized marks payment AUTHORIZED`() {
        val booking = testBooking()
        val payment = testPayment(booking, PaymentStatus.PENDING)
        val event = WebhookEvent(
            source = "TBANK",
            externalId = "ext-123",
            eventType = "tbank.authorized",
            payload = """{"PaymentId":123,"Status":"AUTHORIZED","Success":true,"Amount":200000}""",
        )
        TestIdHelper.setId(event, UUID.randomUUID())

        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-123")).thenReturn(payment)
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any<WebhookEvent>())).thenAnswer { it.arguments[0] }

        whenever(executor.execute<Unit>(any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val work = it.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }

        webhookProcessor.processWebhooks()

        assertEquals(PaymentStatus.AUTHORIZED, payment.status)
        verify(paymentRepository).save(payment)
    }

    @Test
    fun `webhook tbank authorized is no-op for already AUTHORIZED payment`() {
        val booking = testBooking()
        val payment = testPayment(booking, PaymentStatus.AUTHORIZED)
        val event = WebhookEvent(
            source = "TBANK",
            externalId = "ext-123",
            eventType = "tbank.authorized",
            payload = """{"PaymentId":123,"Status":"AUTHORIZED","Success":true,"Amount":200000}""",
        )
        TestIdHelper.setId(event, UUID.randomUUID())

        whenever(webhookEventRepository.findReadyForProcessing(any())).thenReturn(listOf(event))
        whenever(paymentRepository.findByExternalIdForUpdate("ext-123")).thenReturn(payment)
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }
        whenever(webhookEventRepository.save(any<WebhookEvent>())).thenAnswer { it.arguments[0] }

        whenever(executor.execute<Unit>(any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val work = it.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }

        webhookProcessor.processWebhooks()

        // Already AUTHORIZED — no-op, but raw status persisted
        assertEquals(PaymentStatus.AUTHORIZED, payment.status)
    }

    // --- HoldExpiryScheduler tests ---

    @Test
    fun `holdExpiryScheduler captures CONFIRMED booking nearing expiry`() {
        val clockTime = Instant.parse("2025-06-01T12:00:00Z")
        val clock = Clock.fixed(clockTime, ZoneOffset.UTC)
        val booking = testBooking(BookingStatus.CONFIRMED)
        val payment = testPayment(
            booking,
            PaymentStatus.AUTHORIZED,
            holdExpiresAt = clockTime.plusSeconds(1800), // 30 min from now (within 1h margin)
        )

        whenever(paymentRepository.findAuthorizedExpiringBefore(any(), any())).thenReturn(listOf(payment))
        whenever(executor.execute<Unit>(any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val work = it.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }

        val scheduler = HoldExpiryScheduler(paymentRepository, paymentService, executor, meterRegistry, clock)
        scheduler.checkHoldExpiry()

        verify(paymentService).capturePayment(bookingId)
        assertEquals(1.0, meterRegistry.counter("payments.hold_auto_captured").count())
    }

    @Test
    fun `holdExpiryScheduler voids CANCELLED booking nearing expiry`() {
        val clockTime = Instant.parse("2025-06-01T12:00:00Z")
        val clock = Clock.fixed(clockTime, ZoneOffset.UTC)
        val booking = testBooking(BookingStatus.CANCELLED)
        val payment = testPayment(
            booking,
            PaymentStatus.AUTHORIZED,
            holdExpiresAt = clockTime.plusSeconds(1800),
        )

        whenever(paymentRepository.findAuthorizedExpiringBefore(any(), any())).thenReturn(listOf(payment))
        whenever(executor.execute<Unit>(any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val work = it.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }

        val scheduler = HoldExpiryScheduler(paymentRepository, paymentService, executor, meterRegistry, clock)
        scheduler.checkHoldExpiry()

        verify(paymentService).voidPayment(bookingId)
        assertEquals(1.0, meterRegistry.counter("payments.hold_auto_voided").count())
    }

    @Test
    fun `holdExpiryScheduler captures CLIENT_ARRIVED booking nearing expiry`() {
        val clockTime = Instant.parse("2025-06-01T12:00:00Z")
        val clock = Clock.fixed(clockTime, ZoneOffset.UTC)
        val booking = testBooking(BookingStatus.CLIENT_ARRIVED)
        val payment = testPayment(
            booking,
            PaymentStatus.AUTHORIZED,
            holdExpiresAt = clockTime.plusSeconds(1800),
        )

        whenever(paymentRepository.findAuthorizedExpiringBefore(any(), any())).thenReturn(listOf(payment))
        whenever(executor.execute<Unit>(any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val work = it.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }

        val scheduler = HoldExpiryScheduler(paymentRepository, paymentService, executor, meterRegistry, clock)
        scheduler.checkHoldExpiry()

        verify(paymentService).capturePayment(bookingId)
    }

    @Test
    fun `holdExpiryScheduler does nothing when no payments nearing expiry`() {
        val clockTime = Instant.parse("2025-06-01T12:00:00Z")
        val clock = Clock.fixed(clockTime, ZoneOffset.UTC)

        whenever(paymentRepository.findAuthorizedExpiringBefore(any(), any())).thenReturn(emptyList())
        whenever(executor.execute<Unit>(any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val work = it.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }

        val scheduler = HoldExpiryScheduler(paymentRepository, paymentService, executor, meterRegistry, clock)
        scheduler.checkHoldExpiry()

        verify(paymentService, never()).capturePayment(any(), anyOrNull())
        verify(paymentService, never()).voidPayment(any())
    }

    @Test
    fun `holdExpiryScheduler handles capture failure gracefully`() {
        val clockTime = Instant.parse("2025-06-01T12:00:00Z")
        val clock = Clock.fixed(clockTime, ZoneOffset.UTC)
        val booking = testBooking(BookingStatus.CONFIRMED)
        val payment = testPayment(
            booking,
            PaymentStatus.AUTHORIZED,
            holdExpiresAt = clockTime.plusSeconds(1800),
        )

        whenever(paymentRepository.findAuthorizedExpiringBefore(any(), any())).thenReturn(listOf(payment))
        whenever(executor.execute<Unit>(any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            val work = it.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        whenever(paymentService.capturePayment(bookingId)).thenThrow(RuntimeException("provider timeout"))

        val scheduler = HoldExpiryScheduler(paymentRepository, paymentService, executor, meterRegistry, clock)
        // Should not throw
        scheduler.checkHoldExpiry()

        assertEquals(1.0, meterRegistry.counter("payments.hold_expiry_error").count())
    }
}
