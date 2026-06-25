package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.Payment
import com.qleex.payments.entity.Refund
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.enums.RefundStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderRefundStatus
import com.qleex.payments.provider.RefundResponse
import com.qleex.payments.repository.PaymentRepository
import com.qleex.payments.repository.RefundRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import java.math.BigDecimal
import java.time.Instant
import java.util.Optional
import java.util.UUID

/**
 * Money-critical unit tests for [PaymentRefundService.refundPayment].
 *
 * Wired identically to PaymentServiceTest's @BeforeEach (noOpTM, SimpleMeterRegistry,
 * mocked receiptBuilder/refundFailureNotifier). Exercises the over-refund guard,
 * partial vs full status transitions, provider-failure revert, and STUB path.
 */
@ExtendWith(MockitoExtension::class)
class PaymentRefundServiceTest {

    @Mock lateinit var paymentRepository: PaymentRepository
    @Mock lateinit var refundRepository: RefundRepository
    @Mock lateinit var providerPort: PaymentProviderPort
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var receiptBuilder: PaymentReceiptBuilder
    @Mock lateinit var refundFailureNotifier: RefundFailureNotifier

    private lateinit var paymentRefundService: PaymentRefundService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val paymentId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private val clientUser = testUser(role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    // No-op transaction manager for unit tests — commits/rollbacks are no-ops
    private val noOpTM = object : PlatformTransactionManager {
        override fun getTransaction(def: TransactionDefinition?) = SimpleTransactionStatus()
        override fun commit(status: TransactionStatus) {}
        override fun rollback(status: TransactionStatus) {}
    }

    private fun testMasterProfile(): MasterProfile =
        MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId)

    private fun testMasterService(master: MasterProfile = testMasterProfile(), priceKopecks: Long = 100000L): MasterService =
        MasterTestFixtures.masterService(master = master, priceKopecks = priceKopecks, id = serviceId)

    private fun testBooking(): Booking {
        val master = testMasterProfile()
        val service = testMasterService(master)
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = BookingStatus.PENDING,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        TestIdHelper.setId(booking, bookingId)
        return booking
    }

    private fun testPayment(
        amountKopecks: Long = 100000L,
        status: PaymentStatus = PaymentStatus.CAPTURED,
        externalId: String? = "ext-123",
    ): Payment {
        val payment = Payment(
            booking = testBooking(),
            amountKopecks = amountKopecks,
            status = status,
            externalId = externalId,
            platformFeePercentSnapshot = BigDecimal.ZERO,
        )
        TestIdHelper.setId(payment, paymentId)
        return payment
    }

    @BeforeEach
    fun setUp() {
        paymentRefundService = PaymentRefundService(
            paymentRepository = paymentRepository,
            refundRepository = refundRepository,
            providerPort = providerPort,
            auditService = auditService,
            meterRegistry = SimpleMeterRegistry(),
            receiptBuilder = receiptBuilder,
            clock = java.time.Clock.systemUTC(),
            transactionManager = noOpTM,
            refundFailureNotifier = refundFailureNotifier,
        )
    }

    // --- Over-refund rejected ---

    @Test
    fun `refundPayment rejects over-refund - no refund saved, payment status unchanged`() {
        // captured = 100000, existing succeeded = 60000, requested = 50000 → 110000 > 100000 → reject
        val payment = testPayment(amountKopecks = 100000, status = PaymentStatus.CAPTURED)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(60000L)

        paymentRefundService.refundPayment(bookingId, 50000)

        verify(refundRepository, never()).save(any())
        verify(providerPort, never()).refundPayment(any())
        verify(paymentRepository, never()).save(any())
        assertEquals(PaymentStatus.CAPTURED, payment.status)
    }

    // --- Partial refund: payment stays CAPTURED ---

    @Test
    fun `refundPayment partial - refund saved and payment stays CAPTURED`() {
        // captured = 100000, existing = 0, requested = 40000 → 40000 < 100000 → partial
        val payment = testPayment(amountKopecks = 100000, status = PaymentStatus.CAPTURED)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(0L)
        whenever(providerPort.refundPayment(any())).thenReturn(RefundResponse("ref-1", ProviderRefundStatus.SUCCEEDED))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        paymentRefundService.refundPayment(bookingId, 40000)

        verify(refundRepository, atLeastOnce()).save(argThat<Refund> { amountKopecks == 40000L })
        verify(providerPort).refundPayment(any())
        // Payment must remain CAPTURED for a partial refund
        assertEquals(PaymentStatus.CAPTURED, payment.status)
    }

    // --- Full refund: payment → REFUNDED ---

    @Test
    fun `refundPayment full - payment transitions to REFUNDED`() {
        // captured = 100000, existing = 0, requested = 100000 → 100000 >= 100000 → REFUNDED
        val payment = testPayment(amountKopecks = 100000, status = PaymentStatus.CAPTURED)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(0L)
        whenever(providerPort.refundPayment(any())).thenReturn(RefundResponse("ref-1", ProviderRefundStatus.SUCCEEDED))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        paymentRefundService.refundPayment(bookingId, 100000)

        verify(paymentRepository).save(argThat<Payment> { status == PaymentStatus.REFUNDED })
        assertEquals(PaymentStatus.REFUNDED, payment.status)
    }

    @Test
    fun `refundPayment full - remaining balance after prior partial transitions to REFUNDED`() {
        // captured = 100000, existing = 70000, requested = 30000 → 100000 >= 100000 → REFUNDED
        val payment = testPayment(amountKopecks = 100000, status = PaymentStatus.CAPTURED)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(70000L)
        whenever(providerPort.refundPayment(any())).thenReturn(RefundResponse("ref-2", ProviderRefundStatus.SUCCEEDED))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        paymentRefundService.refundPayment(bookingId, 30000)

        assertEquals(PaymentStatus.REFUNDED, payment.status)
    }

    // --- Provider failure (externalId != null): refund FAILED + payment reverted REFUNDED→CAPTURED ---

    @Test
    fun `refundPayment provider failure - refund FAILED and payment reverted to CAPTURED`() {
        val payment = testPayment(amountKopecks = 100000, status = PaymentStatus.CAPTURED, externalId = "ext-123")
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(0L)
        // Full refund → TX1 sets payment REFUNDED; provider then throws.
        whenever(providerPort.refundPayment(any())).thenThrow(RuntimeException("Provider down"))
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }
        // The FAILED-branch revert re-reads the payment via findById and (since it is REFUNDED) flips it back.
        whenever(paymentRepository.findById(paymentId)).thenReturn(Optional.of(payment))

        val savedRefundStatuses = mutableListOf<RefundStatus>()
        whenever(refundRepository.save(any())).thenAnswer {
            val r = it.arguments[0] as Refund
            savedRefundStatuses.add(r.status)
            r
        }

        paymentRefundService.refundPayment(bookingId, 100000)

        // Refund moved PENDING (TX1) → FAILED (TX2 failure branch)
        assertEquals(listOf(RefundStatus.PENDING, RefundStatus.FAILED), savedRefundStatuses)
        // Payment reverted REFUNDED → CAPTURED so a retry is possible
        assertEquals(PaymentStatus.CAPTURED, payment.status)
        // Staff notification fired on failure
        verify(refundFailureNotifier).notifyFailure(any(), any())
    }

    // --- STUB mode (externalId == null): refund SUCCEEDED directly, no provider call ---

    @Test
    fun `refundPayment STUB mode - no provider call, refund marked SUCCEEDED`() {
        val payment = testPayment(amountKopecks = 100000, status = PaymentStatus.CAPTURED, externalId = null)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)
        whenever(refundRepository.sumSucceededAmountKopecksByPaymentId(paymentId)).thenReturn(0L)
        whenever(paymentRepository.save(any<Payment>())).thenAnswer { it.arguments[0] }

        val savedRefundStatuses = mutableListOf<RefundStatus>()
        whenever(refundRepository.save(any())).thenAnswer {
            val r = it.arguments[0] as Refund
            savedRefundStatuses.add(r.status)
            r
        }

        paymentRefundService.refundPayment(bookingId, 100000)

        verify(providerPort, never()).refundPayment(any())
        // PENDING (TX1) then SUCCEEDED (TX2 STUB branch)
        assertEquals(listOf(RefundStatus.PENDING, RefundStatus.SUCCEEDED), savedRefundStatuses)
        // Full amount → REFUNDED
        assertEquals(PaymentStatus.REFUNDED, payment.status)
    }

    // --- Guard short-circuits ---

    @Test
    fun `refundPayment does nothing when payment not found`() {
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(null)

        paymentRefundService.refundPayment(bookingId, 50000)

        verify(refundRepository, never()).save(any())
        verify(providerPort, never()).refundPayment(any())
        verify(paymentRepository, never()).save(any())
    }

    @Test
    fun `refundPayment does nothing when payment not CAPTURED`() {
        val payment = testPayment(amountKopecks = 100000, status = PaymentStatus.PENDING)
        whenever(paymentRepository.findByBookingIdAndRoleForUpdate(bookingId, PaymentRole.DEPOSIT)).thenReturn(payment)

        paymentRefundService.refundPayment(bookingId, 50000)

        verify(refundRepository, never()).save(any())
        verify(providerPort, never()).refundPayment(any())
        verify(paymentRepository, never()).save(any())
    }
}
