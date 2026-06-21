package com.qleex.notifications.handler

import com.qleex.bot.NotificationService
import com.qleex.chat.ChatMessageEventData
import com.qleex.chat.repository.ChatMessageRepository
import com.qleex.chat.repository.ChatReadCursorRepository
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.InboxNotificationService
import com.qleex.notifications.dedup.TelegramDeliveryDedup
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.enums.NotificationEntityType
import com.qleex.notifications.enums.NotificationType
import com.qleex.notifications.preferences.NotificationPreferenceService
import com.qleex.notifications.push.PushDeliveryOrchestrator
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.content.PushContentBuilder
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Component
class ChatNotificationHandler(
    private val inboxService: InboxNotificationService,
    private val notificationService: NotificationService,
    private val objectMapper: ObjectMapper,
    private val redisTemplate: StringRedisTemplate,
    private val messageRepository: ChatMessageRepository,
    private val cursorRepository: ChatReadCursorRepository,
    private val pushOrchestrator: PushDeliveryOrchestrator,
    private val pushContentBuilder: PushContentBuilder,
    private val deliveryRepository: NotificationDeliveryRepository,
    private val preferenceService: NotificationPreferenceService,
    private val userRepository: UserRepository,
    private val pushProperties: WebPushProperties,
    private val meterRegistry: MeterRegistry,
    // B8 / L1 — Clock injection for deterministic retry backoff (also feeds
    // BookingEmailSmsNotificationHandler.calculateNextRetry on line 155 below).
    private val clock: Clock,
    // Wave 2b.5 — persistent dedup wrapper around the Redis-debounced
    // Telegram leg. Redis debounce is for in-burst rate-limiting (5-min
    // TTL), not idempotency: a delayed outbox retry past the window
    // would re-fire without this guard. The dedup row carries the SENT
    // marker once the handler has *processed* the event, regardless of
    // whether the inner Redis check let the send through (rate-limit
    // skip is a feature, not a bug).
    private val telegramDedup: TelegramDeliveryDedup,
    // Phase A1 — dispatch gate. CHAT_MESSAGE_SENT is T2 (real-time, no
    // quiet-hours, no category) — practically only channel-off matters
    // here, but routing through dispatch emits passed/dropped counters.
    // Defaulted-last for test fixture compatibility.
    private val notificationDispatchService: com.qleex.notifications.dispatch.NotificationDispatchService? = null,
    // M4 — real-time WebSocket push. Triggered HERE (outbox consumer) rather than inline in
    // ChatService.sendMessage so it inherits the at-least-once → dedup reliability and never
    // fires for silent MASTER_ONLY system cards (which don't publish CHAT_MESSAGE_SENT).
    // No-op when realtime is disabled; defaulted-last for test fixture compatibility.
    private val realtimePublisher: com.qleex.chat.ws.ChatRealtimePublisher? = null,
    // M8 — per-thread mute. Suppresses the Telegram + push legs only; the in-app inbox row
    // and the WS delivery still happen. Defaulted-last for test fixture compatibility.
    private val threadPrefRepository: com.qleex.chat.entity.ChatThreadPrefRepository? = null,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(ChatNotificationHandler::class.java)

    companion object {
        val TELEGRAM_DEBOUNCE_TTL: Duration = Duration.ofMinutes(5)
    }

    override fun supportedTypes() = setOf(DomainEventType.CHAT_MESSAGE_SENT)

    override fun handle(type: DomainEventType, payload: String) {}

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        try {
            val data = objectMapper.readValue(payload, ChatMessageEventData::class.java)
            handleInbox(data, outboxEventId)
            // Mute suppresses the alerting legs (Telegram + push); in-app + WS still deliver.
            val muted = threadPrefRepository
                ?.findByThreadIdAndUserId(data.threadId, data.recipientId)?.muted == true
            if (!muted) {
                handleTelegram(data, outboxEventId)
                handlePush(data, outboxEventId)
            }
            handleRealtime(data)
        } catch (e: Exception) {
            log.error("ChatNotificationHandler failed for {}: {}", outboxEventId, e.message)
        }
    }

    private fun handleRealtime(data: ChatMessageEventData) {
        val publisher = realtimePublisher ?: return
        publisher.sendChatMessage(
            data.recipientId,
            com.qleex.chat.ws.ChatMessageWsDto(
                // Relationship thread → no booking; route by the thread id instead.
                bookingId = data.bookingId ?: data.threadId,
                threadId = data.threadId,
                messageId = data.messageId,
                senderId = data.senderId,
                preview = data.messagePreview,
                createdAt = data.createdAt,
            ),
        )
        // Recompute the recipient's aggregate unread so the nav badge updates live.
        val total = messageRepository.countUnreadTotalForUser(data.recipientId, Instant.EPOCH)
        publisher.sendUnreadTotal(data.recipientId, total)
    }

    private fun handleInbox(data: ChatMessageEventData, outboxEventId: UUID) {
        inboxService.create(
            recipientId = data.recipientId,
            type = NotificationType.CHAT_MESSAGE,
            title = "Новое сообщение",
            body = "${data.senderName}: ${data.messagePreview}",
            // Relationship thread → deep-link to the thread, not a booking.
            entityId = data.bookingId ?: data.threadId,
            entityType = if (data.bookingId != null) NotificationEntityType.BOOKING else NotificationEntityType.CHAT_THREAD,
        )
    }

    private fun handleTelegram(data: ChatMessageEventData, outboxEventId: UUID) {
        val chatId = data.recipientTelegramChatId ?: return
        // Phase A1 — dispatch gate. TELEGRAM channel always-on today but
        // routed through dispatch for counter emission + future flexibility.
        if (!shouldDispatchVia(NotificationChannel.TELEGRAM, data.recipientId)) return
        // Wave 2b.5 \u2014 two-layer guard:
        //   1. Persistent dedup (outer): blocks an outbox replay of the
        //      same outboxEventId once the handler has processed it.
        //   2. In-burst Redis debounce (inner): rate-limits parallel chat
        //      bursts within a 5-min window; surplus messages collapse
        //      into a summary on subsequent reads.
        // The two are intentionally independent \u2014 Redis covers a real-time
        // hot-loop case, dedup covers a delayed-retry case. The marker is
        // persisted whether or not the inner Redis check let the send
        // through; rate-limit-skip is a feature of this handler, and
        // re-running the handler from an outbox replay must not unblock
        // the user's in-burst limit.
        telegramDedup.onceForUser(outboxEventId, data.recipientId, DomainEventType.CHAT_MESSAGE_SENT.name) {
            val debounceKey = "chat:tg:${data.bookingId ?: data.threadId}:${data.recipientId}"
            try {
                val isFirst = redisTemplate.opsForValue().setIfAbsent(debounceKey, "1", TELEGRAM_DEBOUNCE_TTL) ?: true
                if (isFirst) {
                    // F48: NotificationService.sendRawTelegram \u2192 TelegramBotClient.sendMessage
                    // sends with parse_mode=HTML. Sender name and message preview are
                    // user-controlled, so any '<' / '&' / '>' / '"' must be HTML-escaped
                    // before interpolation to avoid HTTP 400 from Telegram (broken markup
                    // \u2192 silent notification drop) or HTML-tag injection in the rendered
                    // message.
                    val text = "\uD83D\uDCAC ${escapeHtml(data.senderName)}: ${escapeHtml(data.messagePreview)}"
                    // F51: route through the bot that owns the recipient's chat \u2014
                    // sender is the opposite role, so flip it.
                    val scope = if (data.senderRole.equals("MASTER", ignoreCase = true))
                        NotificationService.BotScope.CLIENT
                    else
                        NotificationService.BotScope.MASTER
                    notificationService.sendRawTelegram(chatId, text, scope)
                }
                // After debounce TTL, next message will send summary with unread count
            } catch (e: Exception) {
                // Swallow to preserve existing behavior \u2014 Telegram send
                // failure shouldn't block the broader chat-notification
                // pipeline (inbox + push above already succeeded), and
                // the user can re-read the missed chat via the inbox.
                log.warn("Telegram chat notification failed: {}", e.message)
            }
        }
    }

    private fun escapeHtml(text: String): String =
        text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    private fun handlePush(data: ChatMessageEventData, outboxEventId: UUID) {
        if (!pushProperties.enabled) return

        val userId = data.recipientId
        if (deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(outboxEventId, NotificationChannel.PUSH, userId)) return

        // Phase A1 — dispatch gate. Replaces redundancy with the
        // isChannelEnabled check below as defence-in-depth; counter emitted.
        if (!shouldDispatchVia(NotificationChannel.PUSH, userId)) {
            val user = userRepository.findById(userId).orElse(null) ?: return
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = outboxEventId, user = user, channel = NotificationChannel.PUSH,
                    eventType = "CHAT_MESSAGE_SENT", recipient = "push:$userId",
                    status = DeliveryStatus.SKIPPED, maxAttempts = 3,
                ),
            )
            return
        }

        val enabled = preferenceService.isChannelEnabled(userId, NotificationChannel.PUSH)
        val user = userRepository.findById(userId).orElse(null) ?: return

        if (!enabled) {
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = outboxEventId, user = user, channel = NotificationChannel.PUSH,
                    eventType = "CHAT_MESSAGE_SENT", recipient = "push:$userId",
                    status = DeliveryStatus.SKIPPED, maxAttempts = 3,
                )
            )
            return
        }

        val pushPayload = pushContentBuilder.buildChatPush(data) ?: return
        val delivery = NotificationDelivery(
            outboxEventId = outboxEventId, user = user, channel = NotificationChannel.PUSH,
            eventType = "CHAT_MESSAGE_SENT", recipient = "push:$userId", maxAttempts = 3,
        )
        delivery.attempts = 1
        val result = pushOrchestrator.deliver(delivery, pushPayload)
        when (result) {
            is com.qleex.notifications.delivery.DeliveryResult.Sent -> {
                delivery.status = DeliveryStatus.SENT
                delivery.providerMessageId = result.providerMessageId
                delivery.sentAt = Instant.now(clock)
            }
            is com.qleex.notifications.delivery.DeliveryResult.Failed -> {
                delivery.failureClass = result.failureClass
                delivery.errorMessage = result.message
                if (result.failureClass == com.qleex.notifications.enums.FailureClass.PERMANENT ||
                    result.failureClass == com.qleex.notifications.enums.FailureClass.INVALID_RECIPIENT) {
                    delivery.status = DeliveryStatus.FAILED
                    delivery.failedAt = Instant.now(clock)
                } else {
                    delivery.status = DeliveryStatus.PENDING
                    delivery.nextRetryAt = BookingEmailSmsNotificationHandler.calculateNextRetry(1, clock)
                }
            }
        }
        deliveryRepository.save(delivery)
        meterRegistry.counter("notification.delivery", "channel", "PUSH", "eventType", "CHAT_MESSAGE_SENT", "status", delivery.status.name).increment()
    }

    /** Phase A1 dispatch gate helper — see WaitlistNotificationHandler analogue. */
    private fun shouldDispatchVia(channel: NotificationChannel, userId: UUID): Boolean {
        val service = notificationDispatchService ?: return true
        val c = com.qleex.notifications.dispatch.DomainEventDispatchClassifier
            .classify(DomainEventType.CHAT_MESSAGE_SENT.name)
        return service.shouldDispatchPolicy(
            userId = userId, channel = channel,
            isSuppressible = c.isSuppressible,
            canSuppressByQuietHours = c.canSuppressByQuietHours,
            suppressionCategory = c.suppressionCategory,
            typeLabel = DomainEventType.CHAT_MESSAGE_SENT.name,
        ) == com.qleex.notifications.dispatch.NotificationDispatchService.Decision.SEND
    }
}
