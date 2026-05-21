package com.qleex.notifications.handler

import com.qleex.bot.NotificationService
import com.qleex.chat.ChatMessageEventData
import com.qleex.chat.repository.ChatMessageRepository
import com.qleex.chat.repository.ChatReadCursorRepository
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.InboxNotificationService
import com.qleex.notifications.dedup.TelegramDeliveryDedup
import com.qleex.notifications.enums.NotificationEntityType
import com.qleex.notifications.enums.NotificationType
import com.qleex.notifications.preferences.NotificationPreferenceService
import com.qleex.notifications.push.PushDeliveryOrchestrator
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.content.PushContentBuilder
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChatNotificationHandlerTest {

    @Mock lateinit var inboxService: InboxNotificationService

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var valueOps: ValueOperations<String, String>

    @Mock lateinit var messageRepository: ChatMessageRepository

    @Mock lateinit var cursorRepository: ChatReadCursorRepository

    @Mock lateinit var pushOrchestrator: PushDeliveryOrchestrator

    @Mock lateinit var pushContentBuilder: PushContentBuilder

    @Mock lateinit var deliveryRepository: NotificationDeliveryRepository

    @Mock lateinit var preferenceService: NotificationPreferenceService

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var telegramDedup: TelegramDeliveryDedup

    private val objectMapper = ObjectMapper()
    private val meterRegistry = SimpleMeterRegistry()
    private val pushProperties = WebPushProperties(enabled = false)
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-22T12:00:00Z"), ZoneOffset.UTC)

    private lateinit var handler: ChatNotificationHandler

    private val aggregateId = UUID.randomUUID()
    private val recipientId = UUID.randomUUID()
    private val bookingId = UUID.randomUUID()

    private val testData = ChatMessageEventData(
        messageId = UUID.randomUUID(),
        threadId = UUID.randomUUID(),
        bookingId = bookingId,
        senderId = UUID.randomUUID(),
        senderName = "Alice",
        senderRole = "CLIENT",
        recipientId = recipientId,
        recipientTelegramChatId = 999L,
        messagePreview = "hello",
        serviceName = "Haircut",
        createdAt = Instant.parse("2026-05-22T11:55:00Z"),
    )

    @BeforeEach
    fun setUp() {
        handler = ChatNotificationHandler(
            inboxService, notificationService, objectMapper, redisTemplate,
            messageRepository, cursorRepository, pushOrchestrator, pushContentBuilder,
            deliveryRepository, preferenceService, userRepository, pushProperties,
            meterRegistry, clock, telegramDedup,
        )
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        // Wave 2b.5 — pass-through default for the dedup helper; replay
        // scenarios override per-test.
        whenever(telegramDedup.onceForUser(any(), any(), any(), any())).thenAnswer { inv ->
            (inv.arguments[3] as () -> Unit).invoke()
            true
        }
    }

    @Test
    fun `routes TG send through dedup helper`() {
        whenever(valueOps.setIfAbsent(any(), eq("1"), eq(Duration.ofMinutes(5)))).thenReturn(true)

        handler.handle(DomainEventType.CHAT_MESSAGE_SENT, objectMapper.writeValueAsString(testData), aggregateId)

        verify(telegramDedup).onceForUser(eq(aggregateId), eq(recipientId), eq("CHAT_MESSAGE_SENT"), any())
        verify(notificationService).sendRawTelegram(eq(999L), argThat { contains("Alice") && contains("hello") }, any())
        verify(inboxService).create(
            recipientId = eq(recipientId),
            type = eq(NotificationType.CHAT_MESSAGE),
            title = any(),
            body = any(),
            entityId = eq(bookingId),
            entityType = eq(NotificationEntityType.BOOKING),
        )
    }

    @Test
    fun `dedup skip short-circuits the TG send on outbox replay`() {
        // Wave 2b.5 — replay scenario: dedup helper reports a prior
        // delivery, so the Redis debounce key + sendRawTelegram must not
        // be touched.
        whenever(telegramDedup.onceForUser(any(), eq(recipientId), eq("CHAT_MESSAGE_SENT"), any()))
            .thenReturn(false)

        handler.handle(DomainEventType.CHAT_MESSAGE_SENT, objectMapper.writeValueAsString(testData), aggregateId)

        verify(notificationService, never()).sendRawTelegram(any(), any(), any())
        verify(valueOps, never()).setIfAbsent(any(), any(), any())
    }

    @Test
    fun `Redis rate-limit skip leaves dedup marker for outbox replay protection`() {
        // The Redis debounce key is already held by an earlier in-burst
        // message → setIfAbsent returns false → no TG send. The dedup
        // helper still marks the event as handled so the outbox doesn't
        // retry-after-debounce-window into a duplicate.
        whenever(valueOps.setIfAbsent(any(), eq("1"), eq(Duration.ofMinutes(5)))).thenReturn(false)

        handler.handle(DomainEventType.CHAT_MESSAGE_SENT, objectMapper.writeValueAsString(testData), aggregateId)

        verify(notificationService, never()).sendRawTelegram(any(), any(), any())
        // The dedup helper was still invoked (the closure ran and decided
        // not to send). The marker row gets written via the helper's
        // post-closure path — exercised in TelegramDeliveryDedupTest.
        verify(telegramDedup).onceForUser(eq(aggregateId), eq(recipientId), eq("CHAT_MESSAGE_SENT"), any())
    }

    @Test
    fun `skips TG when recipient has no chatId`() {
        val noChat = testData.copy(recipientTelegramChatId = null)

        handler.handle(DomainEventType.CHAT_MESSAGE_SENT, objectMapper.writeValueAsString(noChat), aggregateId)

        verify(telegramDedup, never()).onceForUser(any(), any(), any(), any())
        verify(notificationService, never()).sendRawTelegram(any(), any(), any())
    }
}
