package com.qleex.notifications.dedup

import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class TelegramDeliveryDedupTest {

    @Mock lateinit var deliveryRepository: NotificationDeliveryRepository

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var user: User

    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-22T12:00:00Z"), ZoneOffset.UTC)
    private val meterRegistry = SimpleMeterRegistry()

    private lateinit var dedup: TelegramDeliveryDedup

    private val eventId = UUID.randomUUID()
    private val userId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        dedup = TelegramDeliveryDedup(deliveryRepository, userRepository, clock, meterRegistry)
    }

    @Test
    fun `onceForUser fires send and persists marker on first call`() {
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(
            eq(eventId), eq(NotificationChannel.TELEGRAM), eq(userId),
        )).thenReturn(false)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(user))

        var sent = false
        val fired = dedup.onceForUser(eventId, userId, "REBOOK_REMINDER") { sent = true }

        assertTrue(fired)
        assertTrue(sent)
        val captor = ArgumentCaptor.forClass(NotificationDelivery::class.java)
        verify(deliveryRepository).save(captor.capture())
        val saved = captor.value
        assertEquals(eventId, saved.outboxEventId)
        assertEquals(NotificationChannel.TELEGRAM, saved.channel)
        assertEquals(DeliveryStatus.SENT, saved.status)
        assertEquals("tg:$userId", saved.recipient)
        assertEquals(clock.instant(), saved.sentAt)
        assertEquals(1, saved.attempts)
        assertEquals(1.0, meterRegistry.counter("notification.delivery", "channel", "TELEGRAM", "event_type", "REBOOK_REMINDER", "status", "SENT").count())
    }

    @Test
    fun `onceForUser skips send when a prior delivery row exists`() {
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(
            eq(eventId), eq(NotificationChannel.TELEGRAM), eq(userId),
        )).thenReturn(true)

        var sent = false
        val fired = dedup.onceForUser(eventId, userId, "REBOOK_REMINDER") { sent = true }

        assertFalse(fired)
        assertFalse(sent)
        verify(deliveryRepository, never()).save(any())
        assertEquals(1.0, meterRegistry.counter("notification.delivery.dedup_skip", "channel", "TELEGRAM", "event_type", "REBOOK_REMINDER").count())
    }

    @Test
    fun `onceForEvent dedups across users with the event-channel key`() {
        // Wave 2b.5 — BookingNotificationHandler fans out internally; the
        // marker user is just for the FK. The dedup check is event-level.
        whenever(deliveryRepository.existsByOutboxEventIdAndChannel(
            eq(eventId), eq(NotificationChannel.TELEGRAM),
        )).thenReturn(false)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(user))

        var sent = false
        val fired = dedup.onceForEvent(eventId, userId, "BOOKING_CREATED") { sent = true }

        assertTrue(fired)
        assertTrue(sent)
        val captor = ArgumentCaptor.forClass(NotificationDelivery::class.java)
        verify(deliveryRepository).save(captor.capture())
        assertEquals("tg:event", captor.value.recipient)
    }

    @Test
    fun `onceForEvent short-circuits on second invocation`() {
        whenever(deliveryRepository.existsByOutboxEventIdAndChannel(
            eq(eventId), eq(NotificationChannel.TELEGRAM),
        )).thenReturn(true)

        var sent = false
        val fired = dedup.onceForEvent(eventId, userId, "BOOKING_CREATED") { sent = true }

        assertFalse(fired)
        assertFalse(sent)
        verify(deliveryRepository, never()).save(any())
    }

    @Test
    fun `send failure does not leave a marker so retry can re-fire`() {
        // Wave 2b.5 — the send-then-mark ordering is load-bearing: if the
        // send throws we MUST NOT have written the marker, so the next
        // outbox retry re-fires the send (double-notify worst case is
        // preferred over lost-notification worst case).
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(
            any(), eq(NotificationChannel.TELEGRAM), any(),
        )).thenReturn(false)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.of(user))

        val exception = assertThrows(RuntimeException::class.java) {
            dedup.onceForUser(eventId, userId, "REBOOK_REMINDER") {
                throw RuntimeException("Telegram 5xx")
            }
        }
        assertEquals("Telegram 5xx", exception.message)
        verify(deliveryRepository, never()).save(any())
        assertEquals(1.0, meterRegistry.counter("notification.delivery", "channel", "TELEGRAM", "event_type", "REBOOK_REMINDER", "status", "FAILED").count())
    }

    @Test
    fun `marker user not found short-circuits without sending`() {
        // The handler is supposed to look up a valid user, but tests +
        // production both reach a steady state where a stale event refers
        // to a user that has since been hard-deleted. Skip rather than
        // crash the handler.
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(
            any(), eq(NotificationChannel.TELEGRAM), any(),
        )).thenReturn(false)
        whenever(userRepository.findById(eq(userId))).thenReturn(Optional.empty())

        var sent = false
        val fired = dedup.onceForUser(eventId, userId, "REBOOK_REMINDER") { sent = true }

        assertFalse(fired)
        assertFalse(sent)
        verify(deliveryRepository, never()).save(any())
        // The send was never attempted, so no SENT or FAILED counter ticks.
        assertNotNull(meterRegistry)
        assertNull(meterRegistry.find("notification.delivery").tag("status", "SENT").counter())
    }
}
