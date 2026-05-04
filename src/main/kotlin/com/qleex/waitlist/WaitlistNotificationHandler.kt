package com.qleex.waitlist

import com.qleex.bot.NotificationService
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.InboxNotificationService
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
import com.qleex.users.repository.UserRepository
import com.qleex.waitlist.dto.WaitlistNotificationData
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Component
class WaitlistNotificationHandler(
    private val inboxService: InboxNotificationService,
    private val notificationService: NotificationService,
    private val pushContentBuilder: PushContentBuilder,
    private val pushOrchestrator: PushDeliveryOrchestrator,
    private val deliveryRepository: NotificationDeliveryRepository,
    private val preferenceService: NotificationPreferenceService,
    private val userRepository: UserRepository,
    private val objectMapper: ObjectMapper,
    private val pushProperties: WebPushProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(DomainEventType.WAITLIST_SLOT_AVAILABLE)

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant preferred
    }

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        try {
            val data = objectMapper.readValue(payload, WaitlistNotificationData::class.java)
            handleInbox(data, aggregateId)
            handleTelegram(data)
            handlePush(data, aggregateId)
        } catch (e: Exception) {
            log.error("Failed to handle waitlist notification {}: {}", aggregateId, e.message)
        }
    }

    private fun handleInbox(data: WaitlistNotificationData, aggregateId: UUID) {
        inboxService.create(
            recipientId = data.clientId,
            type = NotificationType.WAITLIST_AVAILABLE,
            title = "Появился свободный слот!",
            body = "${data.serviceName} у ${data.masterDisplayName}, ${data.desiredDate}",
            entityId = data.masterProfileId,
            entityType = NotificationEntityType.WAITLIST,
        )
    }

    private fun handleTelegram(data: WaitlistNotificationData) {
        val chatId = data.clientChatId ?: return
        val deepLinkUrl = notificationService.buildWaitlistDeepLink(data)
        notificationService.sendWaitlistAvailable(chatId, data, deepLinkUrl)
    }

    private fun handlePush(data: WaitlistNotificationData, aggregateId: UUID) {
        if (!pushProperties.enabled) return

        if (deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(
                aggregateId, NotificationChannel.PUSH, data.clientId)) return

        val enabled = preferenceService.isChannelEnabled(data.clientId, NotificationChannel.PUSH)
        val user = userRepository.findById(data.clientId).orElse(null) ?: return

        if (!enabled) {
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = aggregateId,
                    user = user,
                    channel = NotificationChannel.PUSH,
                    eventType = DomainEventType.WAITLIST_SLOT_AVAILABLE.name,
                    recipient = "push:${data.clientId}",
                    status = DeliveryStatus.SKIPPED,
                    maxAttempts = 3,
                )
            )
            return
        }

        val payload = pushContentBuilder.buildWaitlistPush(data)
        val delivery = NotificationDelivery(
            outboxEventId = aggregateId,
            user = user,
            channel = NotificationChannel.PUSH,
            eventType = DomainEventType.WAITLIST_SLOT_AVAILABLE.name,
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
            "eventType", DomainEventType.WAITLIST_SLOT_AVAILABLE.name,
            "status", delivery.status.name).increment()
    }
}
