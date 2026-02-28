package com.qlee.payments

import com.qlee.payments.entity.Payment
import com.qlee.payments.repository.PaymentRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class CreatePaymentRetrySchedulerTest {

    @Mock lateinit var paymentRepository: PaymentRepository
    @Mock lateinit var paymentService: PaymentService

    private val meterRegistry = SimpleMeterRegistry()
    private lateinit var scheduler: CreatePaymentRetryScheduler

    @BeforeEach
    fun setUp() {
        scheduler = CreatePaymentRetryScheduler(paymentRepository, paymentService, meterRegistry)
    }

    @Test
    fun `does nothing when no stale creating payments`() {
        whenever(paymentRepository.findCreatingOlderThan(any())).thenReturn(emptyList())

        scheduler.retryCreatingPayments()

        verify(paymentService, never()).retryCreatingPayment(any())
    }

    @Test
    fun `retries each stale creating payment and increments metric`() {
        val payment = mock<Payment>()
        whenever(paymentRepository.findCreatingOlderThan(any())).thenReturn(listOf(payment))

        scheduler.retryCreatingPayments()

        verify(paymentService).retryCreatingPayment(payment)
        assertEquals(1.0, meterRegistry.counter("create_payment.retry").count(), 0.01)
        assertEquals(0.0, meterRegistry.counter("create_payment.failed").count(), 0.01)
    }

    @Test
    fun `increments failed metric on exception and continues processing remaining payments`() {
        val failPayment = mock<Payment>()
        val okPayment = mock<Payment>()
        whenever(paymentRepository.findCreatingOlderThan(any())).thenReturn(listOf(failPayment, okPayment))
        doThrow(RuntimeException("Provider down")).whenever(paymentService).retryCreatingPayment(failPayment)

        scheduler.retryCreatingPayments()

        verify(paymentService).retryCreatingPayment(okPayment)
        assertEquals(1.0, meterRegistry.counter("create_payment.failed").count(), 0.01)
        assertEquals(1.0, meterRegistry.counter("create_payment.retry").count(), 0.01)
    }
}
