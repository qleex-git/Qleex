package com.qleex.notifications.repository

import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.NotificationChannel
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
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

    /**
     * PR-29 §7.7 — PII scrub for SENT rows past their retention window
     * (90 days from `sentAt`). The row stays for analytics + audit
     * lookup (status, timestamps, attempts, eventType, recipient
     * preserved); only the body columns that hold rendered PII
     * (subject, htmlBody, plainBody, textBody) are NULLed.
     *
     * `body IS NOT NULL` guard makes the scrub idempotent — re-running
     * on a row whose bodies were already scrubbed touches zero rows,
     * so a daily cron + the periodic gauge / health check never
     * thrash. `WHERE htmlBody IS NOT NULL OR plainBody IS NOT NULL OR
     * textBody IS NOT NULL` covers the EMAIL (html+plain) and SMS
     * (text) cases without false-positive scrubbing of SKIPPED rows
     * that had no bodies persisted to begin with.
     *
     * Returns Int (count of rows updated) for the metric counter.
     */
    @Modifying
    @Query(
        """
        UPDATE NotificationDelivery d
           SET d.subject = NULL,
               d.htmlBody = NULL,
               d.plainBody = NULL,
               d.textBody = NULL
         WHERE d.status = 'SENT'
           AND d.sentAt < :cutoff
           AND (d.htmlBody IS NOT NULL OR d.plainBody IS NOT NULL OR d.textBody IS NOT NULL)
        """
    )
    fun scrubBodiesForSentBefore(@Param("cutoff") cutoff: Instant): Int

    /**
     * PR-29 §7.7 — PII scrub for FAILED rows. Shorter retention (30
     * days from `failedAt`) than SENT because failure is already known
     * at the time and the body is less likely to be useful for
     * post-hoc support questions ("why did the user not receive the
     * email" — answered by failureClass + errorMessage; the body
     * itself rarely matters). Same idempotent guard as the SENT
     * variant.
     *
     * PENDING rows are deliberately NOT scrubbed — they're in active
     * retry, the retry processor (NotificationDeliveryRetryProcessor)
     * needs the body to re-dispatch. A row that's been PENDING 30+
     * days is a stuck-retry scenario worth investigating, not
     * data to scrub.
     */
    @Modifying
    @Query(
        """
        UPDATE NotificationDelivery d
           SET d.subject = NULL,
               d.htmlBody = NULL,
               d.plainBody = NULL,
               d.textBody = NULL
         WHERE d.status = 'FAILED'
           AND d.failedAt < :cutoff
           AND (d.htmlBody IS NOT NULL OR d.plainBody IS NOT NULL OR d.textBody IS NOT NULL)
        """
    )
    fun scrubBodiesForFailedBefore(@Param("cutoff") cutoff: Instant): Int
}
