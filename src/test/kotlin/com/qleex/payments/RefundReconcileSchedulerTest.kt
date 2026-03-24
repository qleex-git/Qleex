package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.Payment
import com.qleex.payments.entity.Refund
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.PaymentProviderPort
import com.qleex.payments.provider.ProviderRefundDetails
import com.qleex.payments.provider.ProviderRefundStatus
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
class RefundReconcileSchedulerTest {

    @Mock lateinit var refundRepository: RefundRepository
    @Mock lateinit var providerPort: PaymentProviderPort
    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
    private lateinit var scheduler: RefundReconcileScheduler

    private val paymentId = UUID.fromString("00000000-0000-0000-0000-000000000060")
    private val refundId = UUID.fromString("00000000-0000-0000-0000-000000000070")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun makeRefund(providerRefundId: String? = "prov-ref-1", status: String = "PENDING"): Refund {
        val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
        val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT)
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow").also {
            it.platformFeePercent = BigDecimal.ZERO
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        }
        val service = MasterService(master = profile, name = "Haircut", priceKopecks = 100000, durationMinutes = 60).also {
            setId(it, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        }
        val booking = Booking(
            client = clientUser,
            master = profile,
            service = service,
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
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = RefundReconcileScheduler(
            refundRepository, providerPort, executor, meterRegistry, staleMinutes = 10L
        )
    }

    @Test
    fun `reconcile updates PENDING refund to SUCCEEDED when provider says succeeded`() {
        val refund = makeRefund(providerRefundId = "prov-ref-1")
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(listOf(refund))
        whenever(providerPort.getRefundDetails("prov-ref-1")).thenReturn(
            ProviderRefundDetails(ProviderRefundStatus.SUCCEEDED, "prov-ref-1")
        )
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        scheduler.reconcilePendingRefunds()

        verify(refundRepository).save(argThat<Refund> { status == "SUCCEEDED" })
        assertEquals("SUCCEEDED", refund.status)
    }

    @Test
    fun `reconcile updates PENDING refund to FAILED when provider says failed`() {
        val refund = makeRefund(providerRefundId = "prov-ref-1")
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(listOf(refund))
        whenever(providerPort.getRefundDetails("prov-ref-1")).thenReturn(
            ProviderRefundDetails(ProviderRefundStatus.FAILED, "prov-ref-1")
        )
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        scheduler.reconcilePendingRefunds()

        verify(refundRepository).save(argThat<Refund> { status == "FAILED" })
        assertEquals("FAILED", refund.status)
        assertEquals(1.0, meterRegistry.counter("refunds.failed").count(), 0.01)
    }

    @Test
    fun `reconcile skips when provider still returns PENDING`() {
        val refund = makeRefund(providerRefundId = "prov-ref-1")
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(listOf(refund))
        whenever(providerPort.getRefundDetails("prov-ref-1")).thenReturn(
            ProviderRefundDetails(ProviderRefundStatus.PENDING, "prov-ref-1")
        )

        scheduler.reconcilePendingRefunds()

        verify(refundRepository, never()).save(any())
        assertEquals("PENDING", refund.status)
    }

    @Test
    fun `reconcile skips when lock not acquired`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        scheduler.reconcilePendingRefunds()

        verify(refundRepository, never()).findPendingWithProviderIdOlderThan(any())
    }

    @Test
    fun `reconcile increments refunds failed metric on FAILED`() {
        val refund = makeRefund(providerRefundId = "prov-ref-fail")
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(listOf(refund))
        whenever(providerPort.getRefundDetails("prov-ref-fail")).thenReturn(
            ProviderRefundDetails(ProviderRefundStatus.FAILED, "prov-ref-fail")
        )
        whenever(refundRepository.save(any())).thenAnswer { it.arguments[0] }

        scheduler.reconcilePendingRefunds()

        assertEquals(1.0, meterRegistry.counter("refunds.failed").count(), 0.01)
    }

    @Test
    fun `reconcile does nothing when no stale PENDING refunds`() {
        whenever(refundRepository.findPendingWithProviderIdOlderThan(any())).thenReturn(emptyList())

        scheduler.reconcilePendingRefunds()

        verify(providerPort, never()).getRefundDetails(any())
        verify(refundRepository, never()).save(any())
    }

    @Test
    fun `reconcile continues with next refund when provider throws for one`() {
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

        scheduler.reconcilePendingRefunds()

        // failRefund: unchanged, okRefund: saved SUCCEEDED
        verify(refundRepository).save(argThat<Refund> { status == "SUCCEEDED" })
        assertEquals("PENDING", failRefund.status)
        assertEquals("SUCCEEDED", okRefund.status)
    }
}
