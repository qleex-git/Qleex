package com.qleex.retention

import com.qleex.bot.NotificationService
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
import com.qleex.retention.content.RebookContentBuilder
import com.qleex.retention.dto.RebookReminderEventData
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class RebookNotificationHandlerTest {

    @Mock lateinit var inboxService: InboxNotificationService

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var pushContentBuilder: PushContentBuilder

    @Mock lateinit var pushOrchestrator: PushDeliveryOrchestrator

    @Mock lateinit var deliveryRepository: NotificationDeliveryRepository

    @Mock lateinit var preferenceService: NotificationPreferenceService

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var telegramDedup: TelegramDeliveryDedup

    private val objectMapper = ObjectMapper()
    private val contentBuilder = RebookContentBuilder()
    private val meterRegistry = SimpleMeterRegistry()
    private val pushProperties = WebPushProperties(enabled = false)
    private lateinit var handler: RebookNotificationHandler

    private val testData = RebookReminderEventData(
        reminderId = UUID.randomUUID(),
        clientId = UUID.randomUUID(),
        clientChatId = 12345L,
        clientTimezone = null,
        masterId = UUID.randomUUID(),
        masterProfileId = UUID.randomUUID(),
        masterDisplayName = "Мастер Анна",
        masterSlug = "anna",
        serviceId = UUID.randomUUID(),
        serviceName = "Маникюр",
        nextSlotAt = null,
        overdueDays = 10,
        masterTimezone = "Europe/Moscow",
        deepLinkUrl = "https://qleex.com/masters/anna?rebook=1",
    )

    @BeforeEach
    fun setUp() {
        handler = RebookNotificationHandler(
            inboxService, notificationService, contentBuilder, pushContentBuilder,
            pushOrchestrator, deliveryRepository, preferenceService, userRepository,
            objectMapper, pushProperties, meterRegistry, Clock.systemUTC(),
            telegramDedup,
        )
        // Wave 2b.5 — pass-through default for the dedup helper; replay
        // scenarios override per-test.
        whenever(telegramDedup.onceForUser(any(), any(), any(), any())).thenAnswer { inv ->
            (inv.arguments[3] as () -> Unit).invoke()
            true
        }
    }

    private fun payloadJson(): String = objectMapper.writeValueAsString(testData)

    @Test
    fun `creates inbox notification`() {
        handler.handle(DomainEventType.REBOOK_REMINDER, payloadJson(), testData.reminderId)

        verify(inboxService).create(
            recipientId = eq(testData.clientId),
            type = eq(NotificationType.REBOOK_REMINDER),
            title = eq("Давно не были у Мастер Анна!"),
            body = eq("Маникюр. Записаться?"),
            entityId = eq(testData.masterProfileId),
            entityType = eq(NotificationEntityType.MASTER),
        )
    }

    @Test
    fun `sends telegram with button`() {
        handler.handle(DomainEventType.REBOOK_REMINDER, payloadJson(), testData.reminderId)

        verify(notificationService).sendRebookReminder(
            eq(12345L),
            argThat { contains("Мастер Анна") && contains("Маникюр") },
            eq("https://qleex.com/masters/anna?rebook=1"),
        )
    }

    @Test
    fun `dedup skip short-circuits the Telegram send on outbox replay`() {
        whenever(telegramDedup.onceForUser(any(), eq(testData.clientId), eq(DomainEventType.REBOOK_REMINDER.name), any()))
            .thenReturn(false)

        handler.handle(DomainEventType.REBOOK_REMINDER, payloadJson(), testData.reminderId)

        verify(notificationService, never()).sendRebookReminder(any(), any(), any())
    }

    @Test
    fun `skips telegram when no chat id`() {
        val noChatData = testData.copy(clientChatId = null)
        val payload = objectMapper.writeValueAsString(noChatData)

        handler.handle(DomainEventType.REBOOK_REMINDER, payload, noChatData.reminderId)

        verify(notificationService, never()).sendRebookReminder(any(), any(), any())
    }

    @Test
    fun `skips push when disabled`() {
        handler.handle(DomainEventType.REBOOK_REMINDER, payloadJson(), testData.reminderId)

        verify(pushOrchestrator, never()).deliver(any(), any())
    }
}
