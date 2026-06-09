package com.qleex.waitlist

import com.qleex.bot.NotificationService
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.InboxNotificationService
import com.qleex.notifications.contact.UserContactResolver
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
import com.qleex.notifications.transport.EmailFeatureFlag
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.repository.UserRepository
import com.qleex.waitlist.dto.WaitlistNotificationData
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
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
    // Wave 2b.5 — Telegram leg now goes through the dedup helper so an
    // outbox retry doesn't send the user a second WAITLIST_AVAILABLE
    // message. Per-user keying is correct here: each event has exactly
    // one recipient (data.clientId).
    private val telegramDedup: TelegramDeliveryDedup,
    // PR-12 — defaulted-last for test-fixture compatibility (existing tests
    // construct this handler positionally without the email leg deps). When
    // null the email branch silently skips and the existing inbox/Telegram/
    // push paths run unchanged.
    private val contactResolver: UserContactResolver? = null,
    private val lifecycleEmailService: LifecycleEmailService? = null,
    private val emailFeatureFlag: EmailFeatureFlag? = null,
    // Phase A1 (CRITICAL) wire-in — quiet-hours + per-category opt-out
    // gate. WAITLIST_AVAILABLE classifies as T2 (canSuppressByQuietHours=false,
    // no category), so dispatch's main job here is enforcing channel-off
    // per Telegram/push/email leg. Defaulted-last for test fixtures —
    // when null, ALL legs run unchanged (preserves pre-A1 behaviour).
    private val notificationDispatchService: com.qleex.notifications.dispatch.NotificationDispatchService? = null,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(DomainEventType.WAITLIST_SLOT_AVAILABLE)

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant preferred
    }

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        try {
            val data = objectMapper.readValue(payload, WaitlistNotificationData::class.java)
            handleInbox(data, outboxEventId)
            handleTelegram(data, outboxEventId)
            handlePush(data, outboxEventId)
            handleEmail(data, outboxEventId)
        } catch (e: Exception) {
            log.error("Failed to handle waitlist notification {}: {}", outboxEventId, e.message)
        }
    }

    private fun handleInbox(data: WaitlistNotificationData, outboxEventId: UUID) {
        inboxService.create(
            recipientId = data.clientId,
            type = NotificationType.WAITLIST_AVAILABLE,
            title = "Появился свободный слот!",
            body = "${data.serviceName} у ${data.masterDisplayName}, ${data.desiredDate}",
            entityId = data.masterProfileId,
            entityType = NotificationEntityType.WAITLIST,
        )
    }

    private fun handleTelegram(data: WaitlistNotificationData, outboxEventId: UUID) {
        val chatId = data.clientChatId ?: return
        // Phase A1 (CRITICAL) — dispatch gate. TELEGRAM channel-off is a
        // no-op today (channel always-on per FE policy) but routing through
        // dispatch emits the dropped/passed counters + future-proofs if the
        // policy flips.
        if (!shouldDispatchVia(NotificationChannel.TELEGRAM, data.clientId)) return
        // Wave 2b.5 — gate on per-(event, user) Telegram dedup. The deep-link
        // build is intentionally inside the closure: it's cheap, and skipping
        // it on the no-op path matches the existing push/email legs' shape.
        telegramDedup.onceForUser(outboxEventId, data.clientId, DomainEventType.WAITLIST_SLOT_AVAILABLE.name) {
            val deepLinkUrl = notificationService.buildWaitlistDeepLink(data)
            notificationService.sendWaitlistAvailable(chatId, data, deepLinkUrl)
        }
    }

    private fun handlePush(data: WaitlistNotificationData, outboxEventId: UUID) {
        if (!pushProperties.enabled) return

        if (deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(
                outboxEventId, NotificationChannel.PUSH, data.clientId)) return

        // Phase A1 — dispatch gate. Replaces the channel-off check below
        // (kept for backward metric-tag compatibility — SKIPPED row still
        // emits the same status name).
        if (!shouldDispatchVia(NotificationChannel.PUSH, data.clientId)) {
            val user = userRepository.findById(data.clientId).orElse(null) ?: return
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = outboxEventId,
                    user = user,
                    channel = NotificationChannel.PUSH,
                    eventType = DomainEventType.WAITLIST_SLOT_AVAILABLE.name,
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
            outboxEventId = outboxEventId,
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

    /**
     * PR-12 — email leg for users in the email-only cohort (no push consent,
     * no Telegram link). Mirrors the push leg's dedup-via-NotificationDelivery
     * + preference-gate shape. Silently skips when:
     *  - email-leg deps not wired (handler constructed without them — test path)
     *  - user has no verified email identity
     *  - user disabled the EMAIL channel
     *  - delivery row already exists for this (event, channel, user) — replay
     *
     * Time-sensitive event: send is synchronous via LifecycleEmailService
     * (matching the security-alert latency reasoning — slots are first-come).
     */
    private fun handleEmail(data: WaitlistNotificationData, outboxEventId: UUID) {
        val resolver = contactResolver ?: return
        val sender = lifecycleEmailService ?: return

        // PR-12 review-fix HIGH-2: feature-flag gate at handler level so events
        // flagged off don't even acquire a dedup row.
        if (emailFeatureFlag?.isEnabled(DomainEventType.WAITLIST_SLOT_AVAILABLE) == false) {
            return
        }

        // Phase A1 — dispatch gate for EMAIL leg. Returns early without
        // even acquiring the dedup row if user has email channel off or
        // (for future-T3 events) opted out via category. Counter recorded.
        if (!shouldDispatchVia(NotificationChannel.EMAIL, data.clientId)) return

        if (deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(
                outboxEventId, NotificationChannel.EMAIL, data.clientId)) return

        val contacts = resolver.resolveVerifiedContacts(data.clientId)
        val email = contacts.email ?: return
        val user = userRepository.findById(data.clientId).orElse(null) ?: return

        val enabled = preferenceService.isChannelEnabled(data.clientId, NotificationChannel.EMAIL)
        val delivery = NotificationDelivery(
            outboxEventId = outboxEventId,
            user = user,
            channel = NotificationChannel.EMAIL,
            eventType = DomainEventType.WAITLIST_SLOT_AVAILABLE.name,
            recipient = email,
            maxAttempts = 3,
        )
        if (!enabled) {
            delivery.status = DeliveryStatus.SKIPPED
            deliveryRepository.save(delivery)
            return
        }
        delivery.attempts = 1

        try {
            val recipientLocale = user.preferredLanguage.toLocale()
            // PR-12 review-fix MED-4: date format follows recipient locale.
            // dd.MM.yyyy for ru (matches the rest of the email family);
            // yyyy-MM-dd ISO for non-ru (cleanly internationalised default).
            val dateFormat = if (recipientLocale.language == "ru") DATE_FORMAT_RU else DATE_FORMAT_ISO
            val result = sender.sendWaitlistSlotAvailable(
                to = email,
                locale = recipientLocale,
                masterDisplayName = data.masterDisplayName,
                serviceName = data.serviceName,
                desiredDateDisplay = data.desiredDate.format(dateFormat),
                slotPickerUrl = notificationService.buildWaitlistDeepLink(data),
            )
            when (result) {
                is DeliveryResult.Sent -> {
                    delivery.status = DeliveryStatus.SENT
                    delivery.providerMessageId = result.providerMessageId
                    delivery.sentAt = Instant.now(clock)
                }
                is DeliveryResult.Failed -> {
                    delivery.failureClass = result.failureClass
                    delivery.errorMessage = result.message
                    delivery.status = if (result.failureClass == FailureClass.PERMANENT ||
                        result.failureClass == FailureClass.INVALID_RECIPIENT
                    ) {
                        delivery.failedAt = Instant.now(clock)
                        DeliveryStatus.FAILED
                    } else {
                        DeliveryStatus.PENDING
                    }
                }
            }
        } catch (e: Exception) {
            log.warn("Waitlist email send FAILED for user={} event={}: {}", data.clientId, outboxEventId, e.message)
            delivery.status = DeliveryStatus.PENDING
            delivery.errorMessage = e.message
        }
        deliveryRepository.save(delivery)
        meterRegistry.counter("notification.delivery", "channel", "EMAIL",
            "eventType", DomainEventType.WAITLIST_SLOT_AVAILABLE.name,
            "status", delivery.status.name).increment()
    }

    /**
     * Phase A1 helper — gate channel through `NotificationDispatchService`.
     * Returns true if dispatch returns SEND (or service not wired —
     * pre-A1 behaviour for test fixtures). WAITLIST_SLOT_AVAILABLE is T2
     * (no quiet-hours, no category) so practically only channel-off
     * matters here; but routing through dispatch ALSO emits the
     * passed/dropped counters used by ops dashboards.
     */
    private fun shouldDispatchVia(channel: NotificationChannel, userId: UUID): Boolean {
        val service = notificationDispatchService ?: return true
        val c = com.qleex.notifications.dispatch.DomainEventDispatchClassifier
            .classify(DomainEventType.WAITLIST_SLOT_AVAILABLE.name)
        return service.shouldDispatchPolicy(
            userId = userId,
            channel = channel,
            isSuppressible = c.isSuppressible,
            canSuppressByQuietHours = c.canSuppressByQuietHours,
            suppressionCategory = c.suppressionCategory,
            typeLabel = DomainEventType.WAITLIST_SLOT_AVAILABLE.name,
        ) == com.qleex.notifications.dispatch.NotificationDispatchService.Decision.SEND
    }

    companion object {
        // PR-12 review-fix MED-4 — locale-aware: ru uses the European
        // dd.MM.yyyy that matches the rest of the email family; non-ru uses
        // ISO yyyy-MM-dd as a culturally-neutral default. Per-locale lookup
        // happens inside handleEmail to keep formatter allocation off the
        // hot path.
        private val DATE_FORMAT_RU: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.forLanguageTag("ru"))
        private val DATE_FORMAT_ISO: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    }
}
