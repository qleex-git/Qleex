package com.qleex.notifications.repository

import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.NotificationChannel
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface NotificationDeliveryRepository : JpaRepository<NotificationDelivery, UUID> {
    fun findByOutboxEventIdAndChannelAndUserId(
        outboxEventId: UUID,
        channel: NotificationChannel,
        userId: UUID,
    ): NotificationDelivery?

    fun existsByOutboxEventIdAndChannelAndUserId(
        outboxEventId: UUID,
        channel: NotificationChannel,
        userId: UUID,
    ): Boolean

    /**
     * PR-12 review-fix HIGH-4 — dedup variant for handlers without a per-user
     * recipient (e.g. gift-card recipient may be unregistered). Used by
     * GiftCardNotificationHandler to skip on outbox replay (at-least-once
     * delivery semantics on JVM crash between handler completion and
     * OutboxProcessingService commit).
     */
    fun existsByOutboxEventIdAndChannel(
        outboxEventId: UUID,
        channel: NotificationChannel,
    ): Boolean

    @Query(
        """
        SELECT d FROM NotificationDelivery d
        WHERE d.status = 'PENDING'
          AND d.nextRetryAt <= :now
          AND d.attempts < d.maxAttempts
        ORDER BY d.nextRetryAt ASC
        """
    )
    fun findRetryable(now: Instant, pageable: Pageable): List<NotificationDelivery>

    fun countByUserIdAndStatus(userId: UUID, status: DeliveryStatus): Long

    /**
     * Webhook back-pointer: lookup by Postbox-issued message id. Used by
     * `PostboxWebhookEventDispatcher` to flip status / failureClass on Bounce / Complaint /
     * Delivery events. The column is non-unique in principle (delete-and-resend would reuse a
     * provider id) but in practice Postbox's MessageID is unique per send call.
     */
    fun findFirstByProviderMessageId(providerMessageId: String): NotificationDelivery?
}
