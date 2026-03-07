package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.lock.SchedulerLockService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentDetails
import com.qleex.payments.provider.ProviderPaymentStatus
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
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReconcileSchedulerTest {

    @Mock lateinit var paymentRepository: PaymentRepository
    @Mock lateinit var paymentService: PaymentService
    @Mock lateinit var providerPort: PaymentProviderPort
    @Mock lateinit var schedulerLockService: SchedulerLockService

    private val meterRegistry = SimpleMeterRegistry()
    private lateinit var scheduler: ReconcileScheduler

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val paymentId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun makePayment(
        externalId: String? = "ext-123",
        status: PaymentStatus = PaymentStatus.PENDING,
        amountKopecks: Int = 20000,
    ): Payment {
        val masterUser = testUser(id = masterUserId, role = Role.MASTER)
        val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT)
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow").also {
            it.platformFeePercent = BigDecimal.ZERO
            setId(it, masterId)
        }
        val service = MasterService(master = profile, name = "Haircut", priceKopecks = 100000, durationMinutes = 60).also {
            setId(it, serviceId)
        }
        val booking = Booking(
            client = clientUser,
            master = profile,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = BookingStatus.CONFIRMED,
        ).also { setId(it, bookingId) }

        return Payment(
            booking = booking,
            amountKopecks = amountKopecks,
            status = status,
            externalId = externalId,
        ).also { setId(it, paymentId) }
    }

    private fun details(
        status: ProviderPaymentStatus,
        amountKopecks: Int = 20000,
        currency: String = "RUB",
        bookingIdStr: String? = null,
        recipientAccountId: String? = null,
    ) = ProviderPaymentDetails(
        status = status,
        amountKopecks = amountKopecks,
        currency = currency,
        metadata = if (bookingIdStr != null) mapOf("booking_id" to bookingIdStr) else emptyMap(),
        recipientAccountId = recipientAccountId,
    )

    @BeforeEach
    fun setUp() {
        @Suppress("UNCHECKED_CAST")
        whenever(schedulerLockService.withLock<Any?>(any(), any(), any())).thenAnswer { invocation ->
            (invocation.arguments[2] as () -> Any?)()
        }
        scheduler = ReconcileScheduler(paymentRepository, paymentService, providerPort, meterRegistry, schedulerLockService, expectedAccountId = "")
    }

    private fun schedulerWithShopId(shopId: String) =
        ReconcileScheduler(paymentRepository, paymentService, providerPort, meterRegistry, schedulerLockService, expectedAccountId = shopId)

    @Test
    fun `reconcile does nothing when no stale payments`() {
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(emptyList())

        scheduler.reconcile()

        verify(providerPort, never()).getPaymentDetails(any())
        verify(paymentService, never()).markDepositCaptured(any())
    }

    @Test
    fun `reconcile marks CAPTURED when provider returns SUCCEEDED`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(details(ProviderPaymentStatus.SUCCEEDED, 20000))

        scheduler.reconcile()

        verify(paymentService).markDepositCaptured("ext-123")
        verify(paymentRepository, never()).save(any())
    }

    @Test
    fun `reconcile marks CANCELED when provider returns CANCELED`() {
        val payment = makePayment(externalId = "ext-456")
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-456")).thenReturn(details(ProviderPaymentStatus.CANCELED))
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }

        scheduler.reconcile()

        verify(paymentService, never()).markDepositCaptured(any())
        verify(paymentRepository).save(argThat<Payment> { status == PaymentStatus.CANCELED })
    }

    @Test
    fun `reconcile skips when provider still returns PENDING`() {
        val payment = makePayment(externalId = "ext-789")
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-789")).thenReturn(details(ProviderPaymentStatus.PENDING))

        scheduler.reconcile()

        verify(paymentService, never()).markDepositCaptured(any())
        verify(paymentRepository, never()).save(any())
        assertEquals(PaymentStatus.PENDING, payment.status)
    }

    @Test
    fun `reconcile skips CAPTURED when amount mismatch`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(details(ProviderPaymentStatus.SUCCEEDED, 15000))

        scheduler.reconcile()

        verify(paymentService, never()).markDepositCaptured(any())
        assertEquals(1.0, meterRegistry.counter("booking.payment.mismatch").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("reconcile.permanent_failure", "reason", "amount_mismatch").count(), 0.01)
    }

    @Test
    fun `reconcile skips CAPTURED when currency is not RUB`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, currency = "USD")
        )

        scheduler.reconcile()

        verify(paymentService, never()).markDepositCaptured(any())
        assertEquals(1.0, meterRegistry.counter("booking.payment.mismatch").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("reconcile.permanent_failure", "reason", "unexpected_currency").count(), 0.01)
    }

    @Test
    fun `reconcile skips CAPTURED when booking_id metadata mismatch`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, bookingIdStr = "00000000-0000-0000-0000-000000000099")
        )

        scheduler.reconcile()

        verify(paymentService, never()).markDepositCaptured(any())
        assertEquals(1.0, meterRegistry.counter("booking.payment.mismatch").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("reconcile.permanent_failure", "reason", "booking_id_mismatch").count(), 0.01)
    }

    @Test
    fun `reconcile captures when matching booking_id in metadata`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, bookingIdStr = bookingId.toString())
        )

        scheduler.reconcile()

        verify(paymentService).markDepositCaptured("ext-123")
    }

    @Test
    fun `reconcile continues processing next payment when one throws`() {
        val failPayment = makePayment(externalId = "ext-fail").also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000061"))
        }
        val okPayment = makePayment(externalId = "ext-ok", amountKopecks = 20000).also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000062"))
        }
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(failPayment, okPayment))
        whenever(providerPort.getPaymentDetails("ext-fail")).thenThrow(RuntimeException("Provider down"))
        whenever(providerPort.getPaymentDetails("ext-ok")).thenReturn(details(ProviderPaymentStatus.SUCCEEDED, 20000))

        scheduler.reconcile()

        verify(paymentService, never()).markDepositCaptured("ext-fail")
        verify(paymentService).markDepositCaptured("ext-ok")
    }

    @Test
    fun `reconcile increments exception counter on failures`() {
        val payment = makePayment(externalId = "ext-fail")
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-fail")).thenThrow(RuntimeException("down"))

        scheduler.reconcile()

        assertEquals(1.0, meterRegistry.counter("reconcile.exceptions").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("reconcile.checked").count(), 0.01)
        assertEquals(0.0, meterRegistry.counter("reconcile.updated").count(), 0.01)
    }

    @Test
    fun `reconcile increments payments pending stale counter`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(details(ProviderPaymentStatus.PENDING))

        scheduler.reconcile()

        assertEquals(1.0, meterRegistry.counter("payments.pending.stale").count(), 0.01)
    }

    @Test
    fun `skips when lock not acquired`() {
        whenever(schedulerLockService.withLock<Any?>(any(), any(), any())).thenReturn(null)

        scheduler.reconcile()

        verify(paymentRepository, never()).findPendingOlderThan(any())
    }

    // --- Task 4: recipient account verification ---

    @Test
    fun `reconcile skips CAPTURED when recipient account mismatches`() {
        val sched = schedulerWithShopId("shop-12345")
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, recipientAccountId = "shop-WRONG")
        )

        sched.reconcile()

        verify(paymentService, never()).markDepositCaptured(any())
        assertEquals(1.0, meterRegistry.counter("booking.payment.mismatch").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("reconcile.permanent_failure", "reason", "recipient_mismatch").count(), 0.01)
    }

    @Test
    fun `reconcile skips recipient check when expectedAccountId is blank (STUB mode)`() {
        // scheduler with expectedAccountId="" — check disabled
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, recipientAccountId = "any-shop-id")
        )

        scheduler.reconcile()

        verify(paymentService).markDepositCaptured("ext-123")
    }

    @Test
    fun `reconcile skips recipient check when recipientAccountId is null in response`() {
        val sched = schedulerWithShopId("shop-12345")
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, recipientAccountId = null)
        )

        sched.reconcile()

        verify(paymentService).markDepositCaptured("ext-123")
    }
}
