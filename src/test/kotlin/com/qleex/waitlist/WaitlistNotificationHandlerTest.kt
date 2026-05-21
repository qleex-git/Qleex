package com.qleex.waitlist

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
import com.qleex.users.repository.UserRepository
import com.qleex.waitlist.dto.WaitlistNotificationData
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class WaitlistNotificationHandlerTest {

    @Mock lateinit var inboxService: InboxNotificationService

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var pushContentBuilder: PushContentBuilder

    @Mock lateinit var pushOrchestrator: PushDeliveryOrchestrator

    @Mock lateinit var deliveryRepository: NotificationDeliveryRepository

    @Mock lateinit var preferenceService: NotificationPreferenceService

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var telegramDedup: TelegramDeliveryDedup

    private val objectMapper = ObjectMapper()
    private val meterRegistry = SimpleMeterRegistry()
    private val pushProperties = WebPushProperties(enabled = false)
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-01T12:00:00Z"), ZoneOffset.UTC)

    private lateinit var handler: WaitlistNotificationHandler

    private val clientId = UUID.randomUUID()
    private val masterProfileId = UUID.randomUUID()
    private val entryId = UUID.randomUUID()

    private val testData = WaitlistNotificationData(
        entryId = entryId,
        clientId = clientId,
        clientChatId = 12345L,
        masterId = UUID.randomUUID(),
        masterProfileId = masterProfileId,
        masterDisplayName = "Мастер Анна",
        masterSlug = "anna",
        serviceId = UUID.randomUUID(),
        serviceName = "Маникюр",
        desiredDate = LocalDate.of(2026, 3, 25),
        masterTimezone = "Europe/Moscow",
    )

    @BeforeEach
    fun setUp() {
        handler = WaitlistNotificationHandler(
            inboxService, notificationService, pushContentBuilder,
            pushOrchestrator, deliveryRepository, preferenceService,
            userRepository, objectMapper, pushProperties, meterRegistry, clock,
            telegramDedup,
        )
        // Wave 2b.5 — default dedup helper to "no prior delivery"
        // (invoke the lambda + return true). Replay-skip path covered
        // by a dedicated test that overrides this stub.
        whenever(telegramDedup.onceForUser(any(), any(), any(), any())).thenAnswer { inv ->
            (inv.arguments[3] as () -> Unit).invoke()
            true
        }
    }

    private fun payloadJson(): String = objectMapper.writeValueAsString(testData)

    @Test
    fun `creates inbox and sends TG with correct text`() {
        whenever(notificationService.buildWaitlistDeepLink(any())).thenReturn("https://qleex.com/masters/anna?date=2026-03-25&service=${testData.serviceId}&source=waitlist")

        handler.handle(DomainEventType.WAITLIST_SLOT_AVAILABLE, payloadJson(), entryId)

        verify(inboxService).create(
            recipientId = eq(clientId),
            type = eq(NotificationType.WAITLIST_AVAILABLE),
            title = eq("Появился свободный слот!"),
            body = argThat { contains("Маникюр") && contains("Мастер Анна") },
            entityId = eq(masterProfileId),
            entityType = eq(NotificationEntityType.WAITLIST),
        )
        verify(notificationService).sendWaitlistAvailable(eq(12345L), any(), any())
    }

    @Test
    fun `dedup skip short-circuits the Telegram send on outbox replay`() {
        // Wave 2b.5 — when the dedup helper reports a prior delivery
        // (replay scenario), notificationService.sendWaitlistAvailable
        // must not fire even though the handler runs again.
        whenever(telegramDedup.onceForUser(any(), eq(clientId), eq(DomainEventType.WAITLIST_SLOT_AVAILABLE.name), any()))
            .thenReturn(false)

        handler.handle(DomainEventType.WAITLIST_SLOT_AVAILABLE, payloadJson(), entryId)

        verify(notificationService, never()).sendWaitlistAvailable(any(), any(), any())
    }

    @Test
    fun `skips TG when no chatId`() {
        val dataNoChatId = testData.copy(clientChatId = null)
        val payload = objectMapper.writeValueAsString(dataNoChatId)

        handler.handle(DomainEventType.WAITLIST_SLOT_AVAILABLE, payload, entryId)

        verify(inboxService).create(
            recipientId = any(),
            type = any(),
            title = any(),
            body = any(),
            entityId = any(),
            entityType = any(),
        )
        verify(notificationService, never()).sendWaitlistAvailable(any(), any(), any())
    }
}
