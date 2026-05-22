package com.qleex.payments

import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.entity.Payment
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
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CreatePaymentRetrySchedulerTest {

    @Mock lateinit var paymentRepository: PaymentRepository

    @Mock lateinit var paymentCreationService: PaymentCreationService

    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.parse("2026-04-21T12:00:00Z"), ZoneOffset.UTC)
    private lateinit var scheduler: CreatePaymentRetryScheduler

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = CreatePaymentRetryScheduler(paymentRepository, paymentCreationService, meterRegistry, executor, clock, creatingExpiryHours = 23L)
    }

    @Test
    fun `does nothing when no stale creating payments`() {
        whenever(paymentRepository.findCreatingOlderThan(any(), any())).thenReturn(emptyList())

        scheduler.retryCreatingPayments()

        verify(paymentCreationService, never()).retryCreatingPayment(any())
    }

    @Test
    fun `retries each stale creating payment and increments metric`() {
        val payment = mock<Payment>()
        whenever(payment.createdAt).thenReturn(Instant.now(clock).minus(10, ChronoUnit.MINUTES))
        whenever(paymentRepository.findCreatingOlderThan(any(), any())).thenReturn(listOf(payment))

        scheduler.retryCreatingPayments()

        verify(paymentCreationService).retryCreatingPayment(payment)
        assertEquals(1.0, meterRegistry.counter("create_payment.retry").count(), 0.01)
        assertEquals(0.0, meterRegistry.counter("create_payment.failed").count(), 0.01)
    }

    @Test
    fun `increments failed metric on exception and continues processing remaining payments`() {
        val failPayment = mock<Payment>()
        val okPayment = mock<Payment>()
        whenever(failPayment.createdAt).thenReturn(Instant.now(clock).minus(10, ChronoUnit.MINUTES))
        whenever(okPayment.createdAt).thenReturn(Instant.now(clock).minus(10, ChronoUnit.MINUTES))
        whenever(paymentRepository.findCreatingOlderThan(any(), any())).thenReturn(listOf(failPayment, okPayment))
        doThrow(RuntimeException("Provider down")).whenever(paymentCreationService).retryCreatingPayment(failPayment)

        scheduler.retryCreatingPayments()

        verify(paymentCreationService).retryCreatingPayment(okPayment)
        assertEquals(1.0, meterRegistry.counter("create_payment.failed").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("create_payment.retry").count(), 0.01)
    }

    @Test
    fun `skips when lock not acquired`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        scheduler.retryCreatingPayments()

        verify(paymentRepository, never()).findCreatingOlderThan(any(), any())
    }

    @Test
    fun `expires CREATING payments older than 23h instead of retrying`() {
        val expiredPayment = mock<Payment>()
        whenever(expiredPayment.createdAt).thenReturn(Instant.now(clock).minus(24, ChronoUnit.HOURS))
        whenever(paymentRepository.findCreatingOlderThan(any(), any())).thenReturn(listOf(expiredPayment))

        scheduler.retryCreatingPayments()

        verify(paymentCreationService).expireCreatingPayment(expiredPayment)
        verify(paymentCreationService, never()).retryCreatingPayment(any())
        assertEquals(1.0, meterRegistry.counter("payments.creating.expired").count(), 0.01)
    }

    @Test
    fun `retries fresh CREATING payments within 23h window`() {
        val freshPayment = mock<Payment>()
        whenever(freshPayment.createdAt).thenReturn(Instant.now(clock).minus(10, ChronoUnit.MINUTES))
        whenever(paymentRepository.findCreatingOlderThan(any(), any())).thenReturn(listOf(freshPayment))

        scheduler.retryCreatingPayments()

        verify(paymentCreationService).retryCreatingPayment(freshPayment)
        verify(paymentCreationService, never()).expireCreatingPayment(any())
        assertEquals(1.0, meterRegistry.counter("create_payment.retry").count(), 0.01)
        assertEquals(0.0, meterRegistry.counter("payments.creating.expired").count(), 0.01)
    }
}
