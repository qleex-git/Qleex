package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.Payment
import com.qleex.payments.entity.Refund
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.enums.RefundStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderPaymentDetails
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.payments.provider.ProviderRefundDetails
import com.qleex.payments.provider.ProviderRefundStatus
import com.qleex.payments.repository.PaymentRepository
import com.qleex.payments.repository.RefundRepository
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
class PaymentReconciliationServiceTest {

    @Mock lateinit var paymentRepository: PaymentRepository

    @Mock lateinit var paymentService: PaymentService

    @Mock lateinit var providerPort: PaymentProviderPort

    @Mock lateinit var refundRepository: RefundRepository

    private val meterRegistry = SimpleMeterRegistry()
    private lateinit var service: PaymentReconciliationService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val paymentId = UUID.fromString("00000000-0000-0000-0000-000000000060")
    private val refundId = UUID.fromString("00000000-0000-0000-0000-000000000070")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun makePayment(
        externalId: String? = "ext-123",
        status: PaymentStatus = PaymentStatus.PENDING,
        amountKopecks: Long = 20000L,
    ): Payment {
        val masterUser = testUser(id = masterUserId, role = Role.MASTER)
        val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT)
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow").also {
            it.platformFeePercent = BigDecimal.ZERO
            setId(it, masterId)
        }
        val svc = MasterService(master = profile, name = "Haircut", priceKopecks = 100000, durationMinutes = 60).also {
            setId(it, serviceId)
        }
        val booking = Booking(
            client = clientUser,
            master = profile,
            service = svc,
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
        amountKopecks: Long = 20000L,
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

    private fun makeRefund(providerRefundId: String? = "prov-ref-1", status: RefundStatus = RefundStatus.PENDING): Refund {
        val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
        val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT)
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow").also {
            it.platformFeePercent = BigDecimal.ZERO
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        }
        val svc = MasterService(master = profile, name = "Haircut", priceKopecks = 100000, durationMinutes = 60).also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        }
        val booking = Booking(
            client = clientUser,
            master = profile,
            service = svc,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = BookingStatus.CONFIRMED,
        ).also { setId(it, UUID.fromString("00000000-0000-0000-0000-000000000040")) }

        val payment = Payment(
            booking = booking,
            amountKopecks = 20000,
            status = PaymentStatus.REFUNDED,
            externalId = "ext-123",
        ).also { setId(it, paymentId) }

        return Refund(
            payment = payment,
            amountKopecks = 20000,
            providerRefundId = providerRefundId,
            idempotencyKey = UUID.randomUUID(),
            status = status,
        ).also { setId(it, refundId) }
    }

    @BeforeEach
    fun setUp() {
        service = PaymentReconciliationService(
            paymentRepository, paymentService, providerPort, refundRepository, meterRegistry,
            clock = java.time.Clock.systemUTC(),
            refundStaleMinutes = 10L,
        )
    }

    // --- reconcileStalePayments ---

    @Test
    fun `reconcileStalePayments returns zeros when no stale payments`() {
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(emptyList())

        val summary = service.reconcileStalePayments()

        assertEquals(ReconcileSummary(0, 0, 0), summary)
        verify(providerPort, never()).getPaymentDetails(any())
        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
    }

    @Test
    fun `reconcileStalePayments marks CAPTURED when provider returns SUCCEEDED`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(details(ProviderPaymentStatus.SUCCEEDED, 20000))

        val summary = service.reconcileStalePayments()

        verify(paymentService).markDepositCaptured(eq("ext-123"), anyOrNull())
        verify(paymentRepository, never()).save(any())
        assertEquals(1, summary.checked)
        assertEquals(1, summary.updated)
        assertEquals(0, summary.errors)
    }

    @Test
    fun `reconcileStalePayments marks CANCELED when provider returns CANCELED`() {
        val payment = makePayment(externalId = "ext-456")
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-456")).thenReturn(details(ProviderPaymentStatus.CANCELED))
        whenever(paymentRepository.save(any())).thenAnswer { it.arguments[0] }

        val summary = service.reconcileStalePayments()

        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
        verify(paymentRepository).save(argThat<Payment> { status == PaymentStatus.CANCELED })
        assertEquals(1, summary.updated)
    }

    @Test
    fun `reconcileStalePayments skips when provider still returns PENDING`() {
        val payment = makePayment(externalId = "ext-789")
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-789")).thenReturn(details(ProviderPaymentStatus.PENDING))

        val summary = service.reconcileStalePayments()

        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
        verify(paymentRepository, never()).save(any())
        assertEquals(PaymentStatus.PENDING, payment.status)
        assertEquals(1, summary.checked)
        assertEquals(0, summary.updated)
    }

    @Test
    fun `reconcileStalePayments skips CAPTURED when amount mismatch`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(details(ProviderPaymentStatus.SUCCEEDED, 15000))

        service.reconcileStalePayments()

        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
        assertEquals(1.0, meterRegistry.counter("booking.payment.mismatch").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("reconcile.permanent_failure", "reason", "amount_mismatch").count(), 0.01)
    }

    @Test
    fun `reconcileStalePayments skips CAPTURED when currency is not RUB`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, currency = "USD")
        )

        service.reconcileStalePayments()

        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
        assertEquals(1.0, meterRegistry.counter("booking.payment.mismatch").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("reconcile.permanent_failure", "reason", "unexpected_currency").count(), 0.01)
    }

    @Test
    fun `reconcileStalePayments skips CAPTURED when booking_id metadata mismatch`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, bookingIdStr = "00000000-0000-0000-0000-000000000099")
        )

        service.reconcileStalePayments()

        verify(paymentService, never()).markDepositCaptured(any(), anyOrNull())
        assertEquals(1.0, meterRegistry.counter("booking.payment.mismatch").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("reconcile.permanent_failure", "reason", "booking_id_mismatch").count(), 0.01)
    }

    @Test
    fun `reconcileStalePayments captures when matching booking_id in metadata`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, bookingIdStr = bookingId.toString())
        )

        service.reconcileStalePayments()

        verify(paymentService).markDepositCaptured(eq("ext-123"), anyOrNull())
    }

    @Test
    fun `reconcileStalePayments continues processing next payment when one throws`() {
        val failPayment = makePayment(externalId = "ext-fail").also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000061"))
        }
        val okPayment = makePayment(externalId = "ext-ok", amountKopecks = 20000).also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000062"))
        }
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(failPayment, okPayment))
        whenever(providerPort.getPaymentDetails("ext-fail")).thenThrow(RuntimeException("Provider down"))
        whenever(providerPort.getPaymentDetails("ext-ok")).thenReturn(details(ProviderPaymentStatus.SUCCEEDED, 20000))

        val summary = service.reconcileStalePayments()

        verify(paymentService, never()).markDepositCaptured(eq("ext-fail"), anyOrNull())
        verify(paymentService).markDepositCaptured(eq("ext-ok"), anyOrNull())
        assertEquals(2, summary.checked)
        assertEquals(1, summary.updated)
        assertEquals(1, summary.errors)
    }

    @Test
    fun `reconcileStalePayments increments exception counter on failures`() {
        val payment = makePayment(externalId = "ext-fail")
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-fail")).thenThrow(RuntimeException("down"))

        service.reconcileStalePayments()

        assertEquals(1.0, meterRegistry.counter("reconcile.exceptions").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("reconcile.checked").count(), 0.01)
        assertEquals(0.0, meterRegistry.counter("reconcile.updated").count(), 0.01)
    }

    @Test
    fun `reconcileStalePayments increments payments pending stale counter`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(details(ProviderPaymentStatus.PENDING))

        service.reconcileStalePayments()

        assertEquals(1.0, meterRegistry.counter("payments.pending.stale").count(), 0.01)
    }

    @Test
    fun `reconcileStalePayments captures even when recipientAccountId differs (no expectedAccountId configured)`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, recipientAccountId = "any-shop-id")
        )

        service.reconcileStalePayments()

        verify(paymentService).markDepositCaptured(eq("ext-123"), anyOrNull())
    }

    @Test
    fun `reconcileStalePayments captures when recipientAccountId is null in response`() {
        val payment = makePayment(externalId = "ext-123", amountKopecks = 20000)
        whenever(paymentRepository.findPendingOlderThan(any(), any())).thenReturn(listOf(payment))
        whenever(providerPort.getPaymentDetails("ext-123")).thenReturn(
            details(ProviderPaymentStatus.SUCCEEDED, 20000, recipientAccountId = null)
        )

        service.reconcileStalePayments()

        verify(paymentService).markDepositCaptured(eq("ext-123"), anyOrNull())
    }

    // --- reconcilePendingRefunds ---

    @Test
    fun `reconcilePendingRefunds returns zero when no stale refunds`() {
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(emptyList())

        val count = service.reconcilePendingRefunds()

        assertEquals(0, count)
        verify(providerPort, never()).getRefundDetails(any())
        verify(refundRepository, never()).save(any())
    }

    @Test
    fun `reconcilePendingRefunds updates PENDING refund to SUCCEEDED`() {
        val refund = makeRefund(providerRefundId = "prov-ref-1")
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(listOf(refund))
        whenever(providerPort.getRefundDetails("prov-ref-1")).thenReturn(
            ProviderRefundDetails(ProviderRefundStatus.SUCCEEDED, "prov-ref-1")
        )
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        val count = service.reconcilePendingRefunds()

        assertEquals(1, count)
        verify(refundRepository).save(argThat<Refund> { status == RefundStatus.SUCCEEDED })
        assertEquals(RefundStatus.SUCCEEDED, refund.status)
    }

    @Test
    fun `reconcilePendingRefunds updates PENDING refund to FAILED`() {
        val refund = makeRefund(providerRefundId = "prov-ref-1")
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(listOf(refund))
        whenever(providerPort.getRefundDetails("prov-ref-1")).thenReturn(
            ProviderRefundDetails(ProviderRefundStatus.FAILED, "prov-ref-1")
        )
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        val count = service.reconcilePendingRefunds()

        assertEquals(1, count)
        verify(refundRepository).save(argThat<Refund> { status == RefundStatus.FAILED })
        assertEquals(RefundStatus.FAILED, refund.status)
        assertEquals(1.0, meterRegistry.counter("refunds.failed").count(), 0.01)
    }

    @Test
    fun `reconcilePendingRefunds skips when provider still returns PENDING`() {
        val refund = makeRefund(providerRefundId = "prov-ref-1")
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(listOf(refund))
        whenever(providerPort.getRefundDetails("prov-ref-1")).thenReturn(
            ProviderRefundDetails(ProviderRefundStatus.PENDING, "prov-ref-1")
        )

        val count = service.reconcilePendingRefunds()

        assertEquals(0, count)
        verify(refundRepository, never()).save(any())
        assertEquals(RefundStatus.PENDING, refund.status)
    }

    @Test
    fun `reconcilePendingRefunds continues with next refund when provider throws for one`() {
        val failRefund = makeRefund(providerRefundId = "prov-fail").also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000071"))
        }
        val okRefund = makeRefund(providerRefundId = "prov-ok").also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000072"))
        }
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(listOf(failRefund, okRefund))
        whenever(providerPort.getRefundDetails("prov-fail")).thenThrow(RuntimeException("Provider down"))
        whenever(providerPort.getRefundDetails("prov-ok")).thenReturn(
            ProviderRefundDetails(ProviderRefundStatus.SUCCEEDED, "prov-ok")
        )
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        val count = service.reconcilePendingRefunds()

        assertEquals(1, count)
        verify(refundRepository).save(argThat<Refund> { status == RefundStatus.SUCCEEDED })
        assertEquals(RefundStatus.PENDING, failRefund.status)
        assertEquals(RefundStatus.SUCCEEDED, okRefund.status)
    }

    @Test
    fun `reconcilePendingRefunds increments refunds failed metric on FAILED`() {
        val refund = makeRefund(providerRefundId = "prov-ref-fail")
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(listOf(refund))
        whenever(providerPort.getRefundDetails("prov-ref-fail")).thenReturn(
            ProviderRefundDetails(ProviderRefundStatus.FAILED, "prov-ref-fail")
        )
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        service.reconcilePendingRefunds()

        assertEquals(1.0, meterRegistry.counter("refunds.failed").count(), 0.01)
    }
}
