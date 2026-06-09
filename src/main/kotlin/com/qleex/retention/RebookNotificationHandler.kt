package com.qleex.retention

import com.qleex.bot.NotificationService
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.InboxNotificationService
import com.qleex.notifications.dedup.TelegramDeliveryDedup
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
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
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Component
class RebookNotificationHandler(
    private val inboxService: InboxNotificationService,
    private val notificationService: NotificationService,
    private val contentBuilder: RebookContentBuilder,
    private val pushContentBuilder: PushContentBuilder,
    private val pushOrchestrator: PushDeliveryOrchestrator,
    private val deliveryRepository: NotificationDeliveryRepository,
    private val preferenceService: NotificationPreferenceService,
    private val userRepository: UserRepository,
    private val objectMapper: ObjectMapper,
    private val pushProperties: WebPushProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    // Wave 2b.5 — Telegram leg goes through per-(event, user) dedup so
    // an outbox retry doesn't re-prompt the client to rebook.
    private val telegramDedup: TelegramDeliveryDedup,
    // Phase A1 — dispatch gate. REBOOK_REMINDER is T3 with explicit
    // category=REBOOK_REMINDERS (most-gated event type). Defaulted-last
    // for test fixture compat.
    private val notificationDispatchService: com.qleex.notifications.dispatch.NotificationDispatchService? = null,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(DomainEventType.REBOOK_REMINDER)

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant preferred
    }

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        try {
            val data = objectMapper.readValue(payload, RebookReminderEventData::class.java)
            handleInbox(data, outboxEventId)
            handleTelegram(data, outboxEventId)
            handlePush(data, outboxEventId)
        } catch (e: Exception) {
            log.error("Failed to handle rebook notification {}: {}", outboxEventId, e.message)
        }
    }

    private fun handleInbox(data: RebookReminderEventData, outboxEventId: UUID) {
        val slotInfo = data.nextSlotAt?.let { contentBuilder.formatSlotDateTime(it, data.masterTimezone) }
        inboxService.create(
            recipientId = data.clientId,
            type = NotificationType.REBOOK_REMINDER,
            title = contentBuilder.buildTitle(data.masterDisplayName),
            body = contentBuilder.buildBody(data.serviceName, slotInfo),
            entityId = data.masterProfileId,
            entityType = NotificationEntityType.MASTER,
        )
    }

    private fun handleTelegram(data: RebookReminderEventData, outboxEventId: UUID) {
        val chatId = data.clientChatId ?: return
        // Phase A1 — dispatch gate (channel-off + quiet-hours + REBOOK_REMINDERS opt-out).
        if (!shouldDispatchVia(NotificationChannel.TELEGRAM, data.clientId)) return
        // Wave 2b.5 — content build is cheap and idempotent; keeping it
        // inside the closure mirrors the email/push legs which also
        // short-circuit the content path on dedup-skip.
        telegramDedup.onceForUser(outboxEventId, data.clientId, DomainEventType.REBOOK_REMINDER.name) {
            val slotInfo = data.nextSlotAt?.let { contentBuilder.formatSlotDateTime(it, data.masterTimezone) }
            val text = contentBuilder.buildTelegramText(data.masterDisplayName, data.serviceName, slotInfo)
            notificationService.sendRebookReminder(chatId, text, data.deepLinkUrl)
        }
    }

    private fun handlePush(data: RebookReminderEventData, outboxEventId: UUID) {
        if (!pushProperties.enabled) return

        if (deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(
                outboxEventId, NotificationChannel.PUSH, data.clientId)) return

        // Phase A1 — dispatch gate.
        if (!shouldDispatchVia(NotificationChannel.PUSH, data.clientId)) {
            val user = userRepository.findById(data.clientId).orElse(null) ?: return
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = outboxEventId,
                    user = user,
                    channel = NotificationChannel.PUSH,
                    eventType = DomainEventType.REBOOK_REMINDER.name,
                    recipient = "push:${data.clientId}",
                    status = DeliveryStatus.SKIPPED,
                    maxAttempts = 3,
                ),
            )
            return
        }

        val enabled = preferenceService.isChannelEnabled(data.clientId, NotificationChannel.PUSH)
        val user = userRepository.findById(data.clientId).orElse(null) ?: return

        if (!enabled) {
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = outboxEventId,
                    user = user,
                    channel = NotificationChannel.PUSH,
                    eventType = DomainEventType.REBOOK_REMINDER.name,
                    recipient = "push:${data.clientId}",
                    status = DeliveryStatus.SKIPPED,
                    maxAttempts = 3,
                )
            )
            return
        }

        val payload = pushContentBuilder.buildRebookPush(data)
        val delivery = NotificationDelivery(
            outboxEventId = outboxEventId,
            user = user,
            channel = NotificationChannel.PUSH,
            eventType = DomainEventType.REBOOK_REMINDER.name,
            recipient = "push:${data.clientId}",
            maxAttempts = 3,
        )
        delivery.attempts = 1

        val result = pushOrchestrator.deliver(delivery, payload)
        when (result) {
            is DeliveryResult.Sent -> {
                delivery.status = DeliveryStatus.SENT
                delivery.providerMessageId = result.providerMessageId
                delivery.sentAt = Instant.now(clock)
            }
            is DeliveryResult.Failed -> {
                delivery.failureClass = result.failureClass
                delivery.errorMessage = result.message
                if (result.failureClass == FailureClass.PERMANENT || result.failureClass == FailureClass.INVALID_RECIPIENT) {
                    delivery.status = DeliveryStatus.FAILED
                    delivery.failedAt = Instant.now(clock)
                } else {
                    delivery.status = DeliveryStatus.PENDING
                }
            }
        }

        deliveryRepository.save(delivery)
        meterRegistry.counter("notification.delivery", "channel", "PUSH",
            "eventType", DomainEventType.REBOOK_REMINDER.name,
            "status", delivery.status.name).increment()
    }

    /** Phase A1 helper — see WaitlistNotificationHandler analogue. */
    private fun shouldDispatchVia(channel: NotificationChannel, userId: UUID): Boolean {
        val service = notificationDispatchService ?: return true
        val c = com.qleex.notifications.dispatch.DomainEventDispatchClassifier
            .classify(DomainEventType.REBOOK_REMINDER.name)
        return service.shouldDispatchPolicy(
            userId = userId, channel = channel,
            isSuppressible = c.isSuppressible,
            canSuppressByQuietHours = c.canSuppressByQuietHours,
            suppressionCategory = c.suppressionCategory,
            typeLabel = DomainEventType.REBOOK_REMINDER.name,
        ) == com.qleex.notifications.dispatch.NotificationDispatchService.Decision.SEND
    }
}
