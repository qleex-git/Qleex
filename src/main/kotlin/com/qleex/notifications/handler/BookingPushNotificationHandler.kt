package com.qleex.notifications.handler

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.BookingMovedEventData
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.preferences.NotificationPreferenceService
import com.qleex.notifications.push.PushDeliveryOrchestrator
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.content.PushContentBuilder
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import io.sentry.Sentry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Component
class BookingPushNotificationHandler(
    private val deliveryRepository: NotificationDeliveryRepository,
    private val preferenceService: NotificationPreferenceService,
    private val pushContentBuilder: PushContentBuilder,
    private val pushOrchestrator: PushDeliveryOrchestrator,
    private val userRepository: UserRepository,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
    private val pushProperties: WebPushProperties,
    // B8 / L1 — same testability + retry-backoff invariant as the sibling
    // BookingEmailSmsNotificationHandler. Previously this class used
    // Instant.now() and the static calculateNextRetry which also used
    // Instant.now() — neither deterministic.
    private val clock: Clock,
    // Phase A1 — dispatch gate. Booking events are T1 (channel-off
    // respected); REMINDER_24H is T2 (channel-off only); REVIEW_CREATED
    // is T3 (channel-off + quiet-hours, no category). Defaulted-last for
    // test fixture compatibility.
    private val notificationDispatchService: com.qleex.notifications.dispatch.NotificationDispatchService? = null,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(BookingPushNotificationHandler::class.java)

    override fun supportedTypes() = setOf(
        DomainEventType.BOOKING_CREATED,
        DomainEventType.BOOKING_CONFIRMED,
        DomainEventType.BOOKING_CANCELLED,
        DomainEventType.BOOKING_COMPLETED,
        DomainEventType.BOOKING_RESCHEDULED,
        DomainEventType.BOOKING_MOVED,
        DomainEventType.AUTO_COMPLETED,
        DomainEventType.REMINDER_24H,
        DomainEventType.REVIEW_CREATED,
    )

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant is used
    }

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        if (!pushProperties.enabled) return

        try {
            if (type == DomainEventType.BOOKING_RESCHEDULED) {
                handleReschedule(payload, outboxEventId)
                return
            }
            if (type == DomainEventType.BOOKING_MOVED) {
                handleMove(payload, outboxEventId)
                return
            }
            val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
            // Booking events always carry bookingId; never fall back to outboxEventId
            // here — it is the OUTBOX EVENT id, not a booking id, so the deep link
            // (/bookings?open=<id>) would 404. Skip rather than emit a broken link.
            val bookingId = data.bookingId
            if (bookingId == null) {
                log.warn("Push skipped for {} (outbox {}): payload has no bookingId", type, outboxEventId)
                return
            }
            val recipients = resolveRecipients(type, data)

            for ((userId, role) in recipients) {
                deliverPush(outboxEventId, userId, type.name) {
                    pushContentBuilder.buildBookingPush(type, data, role, bookingId)
                }
            }
        } catch (e: Exception) {
            // M1 — best-effort by design: a rethrow would roll back the per-recipient
            // NotificationDelivery dedup rows while the provider send (an un-rollback-able
            // side effect) already happened, so a retry would double-send. But the swallow
            // must NOT be silent — surface it to metrics + Sentry so a bug in resolveRecipients
            // / payload parsing / content building is visible instead of a lost notification
            // with no signal.
            log.error("Push handler failed for {} {}: {}", type, outboxEventId, e.message, e)
            meterRegistry.counter("notification.handler.error", "handler", "push", "eventType", type.name).increment()
            Sentry.captureException(e)
        }
    }

    private fun handleReschedule(payload: String, outboxEventId: UUID) {
        val data = objectMapper.readValue(payload, RescheduleEventData::class.java)
        val recipients = listOf(
            data.masterId to RecipientRole.MASTER,
            data.clientId to RecipientRole.CLIENT,
        )
        for ((userId, role) in recipients) {
            deliverPush(outboxEventId, userId, DomainEventType.BOOKING_RESCHEDULED.name) {
                pushContentBuilder.buildReschedulePush(data, role)
            }
        }
    }

    // MASTER in-place move — push only to the CLIENT (the master did it), gated by notifyClient.
    private fun handleMove(payload: String, outboxEventId: UUID) {
        val data = objectMapper.readValue(payload, BookingMovedEventData::class.java)
        val clientId = data.clientId
        if (!data.notifyClient || clientId == null) return
        deliverPush(outboxEventId, clientId, DomainEventType.BOOKING_MOVED.name) {
            pushContentBuilder.buildMovePush(data)
        }
    }

    private fun deliverPush(
        outboxEventId: UUID,
        userId: UUID,
        eventType: String,
        buildPayload: () -> com.qleex.notifications.push.payload.PushPayload?,
    ) {
        if (deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(outboxEventId, NotificationChannel.PUSH, userId)) {
            return
        }

        // Phase A1 — dispatch gate (channel-off + quiet-hours for T3 +
        // category opt-out where applicable). Counter emitted via service.
        if (!shouldDispatchVia(eventType, userId)) {
            val user = userRepository.findById(userId).orElse(null) ?: return
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = outboxEventId,
                    user = user,
                    channel = NotificationChannel.PUSH,
                    eventType = eventType,
                    recipient = "push:$userId",
                    status = DeliveryStatus.SKIPPED,
                    maxAttempts = 3,
                ),
            )
            meterRegistry.counter("notification.delivery", "channel", "PUSH", "eventType", eventType, "status", "SKIPPED").increment()
            return
        }

        val enabled = preferenceService.isChannelEnabled(userId, NotificationChannel.PUSH)
        val user = userRepository.findById(userId).orElse(null) ?: return

        if (!enabled) {
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = outboxEventId,
                    user = user,
                    channel = NotificationChannel.PUSH,
                    eventType = eventType,
                    recipient = "push:$userId",
                    status = DeliveryStatus.SKIPPED,
                    maxAttempts = 3,
                )
            )
            meterRegistry.counter("notification.delivery", "channel", "PUSH", "eventType", eventType, "status", "SKIPPED").increment()
            return
        }

        val payload = buildPayload() ?: return

        val delivery = NotificationDelivery(
            outboxEventId = outboxEventId,
            user = user,
            channel = NotificationChannel.PUSH,
            eventType = eventType,
            recipient = "push:$userId",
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
                    delivery.nextRetryAt = BookingEmailSmsNotificationHandler.calculateNextRetry(1, clock)
                }
            }
        }

        deliveryRepository.save(delivery)
        meterRegistry.counter("notification.delivery", "channel", "PUSH", "eventType", eventType, "status", delivery.status.name).increment()
    }

    /** Phase A1 helper — see WaitlistNotificationHandler analogue. */
    private fun shouldDispatchVia(eventType: String, userId: UUID): Boolean {
        val service = notificationDispatchService ?: return true
        val c = com.qleex.notifications.dispatch.DomainEventDispatchClassifier.classify(eventType)
        return service.shouldDispatchPolicy(
            userId = userId, channel = NotificationChannel.PUSH,
            isSuppressible = c.isSuppressible,
            canSuppressByQuietHours = c.canSuppressByQuietHours,
            suppressionCategory = c.suppressionCategory,
            typeLabel = eventType,
        ) == com.qleex.notifications.dispatch.NotificationDispatchService.Decision.SEND
    }

    private fun resolveRecipients(type: DomainEventType, data: BookingNotificationData): List<Pair<UUID, RecipientRole>> = when (type) {
        DomainEventType.BOOKING_CREATED -> listOf(data.masterId to RecipientRole.MASTER)
        DomainEventType.BOOKING_CONFIRMED -> listOf(data.clientId to RecipientRole.CLIENT)
        DomainEventType.BOOKING_CANCELLED -> {
            if (data.cancelledBy == CancelledBy.CLIENT)
                listOf(data.masterId to RecipientRole.MASTER)
            else
                listOf(data.clientId to RecipientRole.CLIENT)
        }
        DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED ->
            listOf(data.clientId to RecipientRole.CLIENT)
        DomainEventType.REVIEW_CREATED -> listOf(data.masterId to RecipientRole.MASTER)
        DomainEventType.REMINDER_24H -> listOf(
            data.clientId to RecipientRole.CLIENT,
            data.masterId to RecipientRole.MASTER,
        )
        else -> emptyList()
    }
}
