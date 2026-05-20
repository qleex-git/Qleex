package com.qleex.notifications.delivery

import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * F47: until rendered content is persisted on the delivery row, every queued
 * EMAIL/SMS retry resolves to FAILED with the `retry-content-not-persisted`
 * marker — strictly preferable to dispatching blank emails / empty SMS to real
 * users (the previous behaviour). These tests pin the new contract.
 */
@ExtendWith(MockitoExtension::class)
class NotificationDeliveryRetryProcessorTest {

    @Mock lateinit var deliveryRepository: NotificationDeliveryRepository

    @Mock lateinit var emailDeliveryService: EmailDeliveryService

    @Mock lateinit var smsDeliveryService: SmsDeliveryService

    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
    private val frozenNow: Instant = Instant.parse("2026-05-21T12:00:00Z")
    private val clock: Clock = Clock.fixed(frozenNow, ZoneOffset.UTC)
    private lateinit var processor: NotificationDeliveryRetryProcessor

    private val userId = UUID.randomUUID()
    private val user = User(role = Role.CLIENT).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, userId)
    }

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        // Audit-R3 — the processor wraps each retryDelivery() in a
        // TransactionTemplate.executeWithoutResult { ... } so a per-item
        // DB blip doesn't abort the whole batch. A no-op transaction
        // manager satisfies the dependency without an embedded DB in
        // unit tests; the lambda runs synchronously regardless.
        val txManager: org.springframework.transaction.PlatformTransactionManager =
            object : org.springframework.transaction.PlatformTransactionManager {
                override fun getTransaction(
                    definition: org.springframework.transaction.TransactionDefinition?,
                ): org.springframework.transaction.TransactionStatus =
                    org.springframework.transaction.support.SimpleTransactionStatus()
                override fun commit(status: org.springframework.transaction.TransactionStatus) {}
                override fun rollback(status: org.springframework.transaction.TransactionStatus) {}
            }
        processor = NotificationDeliveryRetryProcessor(
            deliveryRepository, emailDeliveryService, smsDeliveryService, meterRegistry, executor, txManager, clock,
        )
    }

    // findRetryable returns ONLY persisted rows in production — id is always non-null. The
    // retry-processor's requireNotNull(delivery.id) (Phase 4-5 follow-up) is a data-integrity
    // guard, not a state we can reach via the real query. Test fixtures must therefore mirror
    // that invariant; passing an explicit id keeps the test focused on the actual retry logic
    // rather than NPE-equivalent on the guard.
    private fun emailDelivery(attempts: Int = 1, maxAttempts: Int = 5): NotificationDelivery =
        NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = user,
            channel = NotificationChannel.EMAIL,
            eventType = "BOOKING_CONFIRMED",
            recipient = "user@example.com",
            status = DeliveryStatus.PENDING,
            attempts = attempts,
            maxAttempts = maxAttempts,
            nextRetryAt = Instant.now().minusSeconds(10),
            id = UUID.randomUUID(),
        )

    private fun smsDelivery(attempts: Int = 1, maxAttempts: Int = 3): NotificationDelivery =
        NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = user,
            channel = NotificationChannel.SMS,
            eventType = "BOOKING_CONFIRMED",
            recipient = "+71234567890",
            status = DeliveryStatus.PENDING,
            attempts = attempts,
            maxAttempts = maxAttempts,
            nextRetryAt = Instant.now().minusSeconds(10),
            id = UUID.randomUUID(),
        )

    @Test
    fun `EMAIL retry without persisted content fails permanently and never calls upstream`() {
        val delivery = emailDelivery()
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))

        processor.processRetries()

        assertEquals(DeliveryStatus.FAILED, delivery.status)
        assertEquals(FailureClass.PERMANENT, delivery.failureClass)
        assertEquals("retry-content-not-persisted", delivery.errorMessage)
        assertNotNull(delivery.failedAt)
        assertNull(delivery.nextRetryAt)
        verify(deliveryRepository).save(delivery)
        verify(emailDeliveryService, never()).send(any(), any(), any(), any(), any())
    }

    @Test
    fun `SMS retry without persisted content fails permanently and never calls upstream`() {
        val delivery = smsDelivery()
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))

        processor.processRetries()

        assertEquals(DeliveryStatus.FAILED, delivery.status)
        assertEquals(FailureClass.PERMANENT, delivery.failureClass)
        assertEquals("retry-content-not-persisted", delivery.errorMessage)
        assertNotNull(delivery.failedAt)
        verify(smsDeliveryService, never()).send(any(), any(), any())
    }

    @Test
    fun `metric counts FAILED_NO_CONTENT for EMAIL skip path`() {
        val delivery = emailDelivery()
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))

        processor.processRetries()

        val counter = meterRegistry.find("notification.retry")
            .tag("channel", "EMAIL")
            .tag("result", "FAILED_NO_CONTENT")
            .counter()
        assertNotNull(counter)
        assertEquals(1.0, counter!!.count())
    }

    @Test
    fun `EMAIL retry with persisted content replays original message and marks SENT on success`() {
        val delivery = emailDelivery(attempts = 1).apply {
            subject = "Booking confirmed"
            htmlBody = "<p>Your booking is confirmed</p>"
            plainBody = "Your booking is confirmed"
        }
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))
        // Phase 4-5 follow-up: retry path now goes through retrySend (preserves
        // delivery.id as Message-ID anchor for webhook correlation).
        whenever(
            emailDeliveryService.retrySend(any(), any(), any(), any(), any(), any(), any()),
        ).thenReturn(DeliveryResult.Sent("provider-msg-1"))

        processor.processRetries()

        assertEquals(DeliveryStatus.SENT, delivery.status)
        assertEquals("provider-msg-1", delivery.providerMessageId)
        assertEquals(2, delivery.attempts)
        verify(emailDeliveryService).retrySend(
            deliveryId = delivery.id!!,
            recipient = "user@example.com",
            subject = "Booking confirmed",
            htmlBody = "<p>Your booking is confirmed</p>",
            plainBody = "Your booking is confirmed",
            eventType = "BOOKING_CONFIRMED",
        )
    }

    @Test
    fun `SMS retry with persisted text replays original message`() {
        val delivery = smsDelivery(attempts = 1).apply { textBody = "Booking confirmed: 12:00" }
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))
        whenever(smsDeliveryService.send(any(), any(), any())).thenReturn(DeliveryResult.Sent())

        processor.processRetries()

        assertEquals(DeliveryStatus.SENT, delivery.status)
        verify(smsDeliveryService).send("+71234567890", "Booking confirmed: 12:00", "BOOKING_CONFIRMED")
    }

    @Test
    fun `EMAIL retry with persisted content but transient failure schedules next retry`() {
        val delivery = emailDelivery(attempts = 1, maxAttempts = 5).apply {
            subject = "Booking"
            htmlBody = "<p>Hi</p>"
            plainBody = "Hi"
        }
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))
        whenever(
            emailDeliveryService.retrySend(any(), any(), any(), any(), any(), any(), any()),
        ).thenReturn(DeliveryResult.Failed(FailureClass.TRANSIENT, "smtp 5xx"))

        processor.processRetries()

        assertEquals(DeliveryStatus.PENDING, delivery.status)
        assertEquals(2, delivery.attempts)
        assertNotNull(delivery.nextRetryAt)
    }

    @Test
    fun `PUSH retry still marks failed and never blocks scheduler`() {
        val delivery = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = user,
            channel = NotificationChannel.PUSH,
            eventType = "BOOKING_CONFIRMED",
            recipient = "endpoint-id",
            status = DeliveryStatus.PENDING,
            attempts = 1,
            maxAttempts = 5,
            nextRetryAt = Instant.now().minusSeconds(10),
        )
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))

        processor.processRetries()

        assertEquals(DeliveryStatus.FAILED, delivery.status)
        assertNotNull(delivery.failedAt)
    }
}
