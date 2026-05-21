package com.qleex.notifications.dedup

import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Wave 2b.5 — outbox handler idempotency hardening (gates Wave 2c).
 *
 * Telegram is fire-and-forget: there is no retry processor that re-reads
 * PENDING rows the way [NotificationDeliveryRetryProcessor] does for
 * EMAIL / SMS. Idempotency therefore has to be enforced at handler entry
 * time so that when the outbox machinery retries a handler (transient
 * failure, JVM crash between handler completion and OutboxProcessingService
 * commit, or per-handler retry once Wave 2c flag is on) we don't ship the
 * user a second Telegram message.
 *
 * Two flavours of guard:
 *
 *  - [onceForUser]: per-(event, user) dedup. Used when the handler emits
 *    one Telegram message to one identified recipient (Waitlist, Rebook,
 *    Favorite). Keys on `existsByOutboxEventIdAndChannelAndUserId`.
 *
 *  - [onceForEvent]: per-event dedup. Used when a single handler fans
 *    out internally to multiple recipients (BookingNotificationHandler,
 *    ChatNotificationHandler). Keys on `existsByOutboxEventIdAndChannel`
 *    so a single marker row covers the whole event; the marker user is
 *    a representative recipient picked by the caller (sufficient for
 *    the NOT NULL FK, semantically irrelevant for the dedup check).
 *
 * The marker row is persisted *after* the send. Ordering rationale:
 *
 *  - send-then-mark: a failure between send and mark leaves no row, so
 *    the next outbox retry re-fires the send (worst case = double notify).
 *  - mark-then-send: a failure between mark and send leaves a marker but
 *    no actual notification, and the retry skips because the marker is
 *    there (lost notification).
 *
 * We pick double-notify-on-failure over lost-notification-on-failure: the
 * outbox retry path is the safety net, and a duplicate Telegram message
 * is recoverable; a missed booking reminder is not.
 */
@Component
class TelegramDeliveryDedup(
    private val deliveryRepository: NotificationDeliveryRepository,
    private val userRepository: UserRepository,
    private val clock: Clock,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(TelegramDeliveryDedup::class.java)

    /** See class kdoc. Returns true if [send] fired; false if a prior retry already delivered. */
    fun onceForUser(
        outboxEventId: UUID,
        userId: UUID,
        eventType: String,
        send: () -> Unit,
    ): Boolean {
        val alreadySent = deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(
            outboxEventId, NotificationChannel.TELEGRAM, userId,
        )
        return runGuarded(alreadySent, outboxEventId, userId, eventType, "tg:$userId", send)
    }

    /** See class kdoc. [markerUserId] is required to satisfy the FK on the marker row. */
    fun onceForEvent(
        outboxEventId: UUID,
        markerUserId: UUID,
        eventType: String,
        send: () -> Unit,
    ): Boolean {
        val alreadySent = deliveryRepository.existsByOutboxEventIdAndChannel(
            outboxEventId, NotificationChannel.TELEGRAM,
        )
        return runGuarded(alreadySent, outboxEventId, markerUserId, eventType, "tg:event", send)
    }

    private fun runGuarded(
        alreadySent: Boolean,
        outboxEventId: UUID,
        markerUserId: UUID,
        eventType: String,
        recipient: String,
        send: () -> Unit,
    ): Boolean {
        if (alreadySent) {
            meterRegistry.counter(
                "notification.delivery.dedup_skip",
                "channel", "TELEGRAM",
                "event_type", eventType,
            ).increment()
            return false
        }
        val user = userRepository.findById(markerUserId).orElse(null) ?: run {
            log.debug("Telegram dedup skipped: marker user {} not found", markerUserId)
            return false
        }
        try {
            send()
        } catch (e: Exception) {
            meterRegistry.counter(
                "notification.delivery",
                "channel", "TELEGRAM",
                "event_type", eventType,
                "status", "FAILED",
            ).increment()
            throw e
        }
        deliveryRepository.save(
            NotificationDelivery(
                outboxEventId = outboxEventId,
                user = user,
                channel = NotificationChannel.TELEGRAM,
                eventType = eventType,
                recipient = recipient,
                status = DeliveryStatus.SENT,
                maxAttempts = 1,
            ).also {
                it.attempts = 1
                it.sentAt = Instant.now(clock)
            },
        )
        meterRegistry.counter(
            "notification.delivery",
            "channel", "TELEGRAM",
            "event_type", eventType,
            "status", "SENT",
        ).increment()
        return true
    }
}
