package com.qleex.notifications.delivery

import com.qleex.common.scheduling.JobConfig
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageRequest
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class NotificationDeliveryRetryProcessorTest {

    @Mock lateinit var deliveryRepository: NotificationDeliveryRepository
    @Mock lateinit var emailDeliveryService: EmailDeliveryService
    @Mock lateinit var smsDeliveryService: SmsDeliveryService
    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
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
        processor = NotificationDeliveryRetryProcessor(
            deliveryRepository, emailDeliveryService, smsDeliveryService, meterRegistry, executor,
        )
    }

    private fun emailDelivery(attempts: Int = 1, maxAttempts: Int = 5): NotificationDelivery {
        return NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = user,
            channel = NotificationChannel.EMAIL,
            eventType = "BOOKING_CONFIRMED",
            recipient = "user@example.com",
            status = DeliveryStatus.PENDING,
            attempts = attempts,
            maxAttempts = maxAttempts,
            nextRetryAt = Instant.now().minusSeconds(10),
        )
    }

    @Test
    fun `processes retryable deliveries and updates status`() {
        val delivery = emailDelivery()
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())

        processor.processRetries()

        assertEquals(DeliveryStatus.SENT, delivery.status)
        verify(deliveryRepository).save(delivery)
    }

    @Test
    fun `successful retry sets SENT`() {
        val delivery = emailDelivery(attempts = 2)
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent("msg-123"))

        processor.processRetries()

        assertEquals(DeliveryStatus.SENT, delivery.status)
        assertEquals("msg-123", delivery.providerMessageId)
        assertNotNull(delivery.sentAt)
        assertEquals(3, delivery.attempts)
    }

    @Test
    fun `transient failure increments attempts and recalculates nextRetryAt`() {
        val delivery = emailDelivery(attempts = 1)
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any()))
            .thenReturn(DeliveryResult.Failed(FailureClass.TRANSIENT, "Timeout"))

        processor.processRetries()

        assertEquals(DeliveryStatus.PENDING, delivery.status)
        assertEquals(2, delivery.attempts)
        assertNotNull(delivery.nextRetryAt)
    }

    @Test
    fun `max attempts reached sets FAILED`() {
        val delivery = emailDelivery(attempts = 4, maxAttempts = 5)
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any()))
            .thenReturn(DeliveryResult.Failed(FailureClass.TRANSIENT, "Timeout"))

        processor.processRetries()

        assertEquals(DeliveryStatus.FAILED, delivery.status)
        assertNotNull(delivery.failedAt)
    }

    @Test
    fun `permanent failure sets FAILED immediately`() {
        val delivery = emailDelivery(attempts = 1)
        whenever(deliveryRepository.findRetryable(any(), any())).thenReturn(listOf(delivery))
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any()))
            .thenReturn(DeliveryResult.Failed(FailureClass.PERMANENT, "Mailbox does not exist"))

        processor.processRetries()

        assertEquals(DeliveryStatus.FAILED, delivery.status)
        assertNotNull(delivery.failedAt)
        assertEquals(2, delivery.attempts)
    }
}
