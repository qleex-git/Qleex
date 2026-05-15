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
     * Idempotency guard: WHERE includes `subject IS NOT NULL OR ...`
     * over all four scrubbable columns. Re-running on an already-
     * scrubbed row matches zero rows so the cron + the periodic
     * health check never thrash. PR-29 review-fix HIGH-2: subject was
     * missing from the guard in the original draft, leaving the
     * (rare) "subject set but bodies NULL" case unscrubbed — subject
     * itself can carry PII ("Запись подтверждена с мастером Анна").
     *
     * `@Modifying(clearAutomatically=true, flushAutomatically=true)`
     * is the established codebase pattern (UserRepository line 20;
     * AdminBootstrapService line 282 documents the failure mode). A
     * bulk UPDATE bypasses the persistence context — without these
     * flags, any cached entity instances in the open EntityManager
     * session keep their pre-scrub body values, and a concurrent read
     * inside the same TX would see stale non-NULL bodies. PR-29
     * review-fix HIGH-1.
     *
     * PENDING rows are deliberately NOT scrubbed (WHERE status='SENT'
     * filter): they're in active retry, the retry processor needs the
     * body to re-dispatch. A row stuck in PENDING for 30+ days is a
     * bug to investigate, not data to scrub.
     *
     * Returns Int (count of rows updated) for the metric counter.
     *
     * TODO scaling note: a single unbounded UPDATE on a TEXT column
     * can hold row-level write locks for tens of seconds on tables
     * with hundreds of thousands of rows. At launch scale this is
     * fine. Paginate (LIMIT + ORDER BY id) before the table grows
     * past ~100K rows or the 04:15 UTC window starts overlapping the
     * next-day run / starves the retry processor.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE NotificationDelivery d
           SET d.subject = NULL,
               d.htmlBody = NULL,
               d.plainBody = NULL,
               d.textBody = NULL
         WHERE d.status = 'SENT'
           AND d.sentAt < :cutoff
           AND (d.subject IS NOT NULL
                OR d.htmlBody IS NOT NULL
                OR d.plainBody IS NOT NULL
                OR d.textBody IS NOT NULL)
        """
    )
    fun scrubBodiesForSentBefore(@Param("cutoff") cutoff: Instant): Int

    /**
     * PR-29 §7.7 — PII scrub for FAILED rows. Shorter retention (30
     * days from `failedAt`) than SENT because failure is already known
     * at the time and the body is less likely to be useful for
     * post-hoc support questions ("why did the user not receive the
     * email" — answered by failureClass + errorMessage; the body
     * itself rarely matters). Same idempotent guard + cache-clear
     * flags as the SENT variant.
     *
     * PENDING rows are deliberately NOT scrubbed (WHERE status='FAILED'
     * filter) — see [scrubBodiesForSentBefore] for the retry-processor
     * rationale.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        """
        UPDATE NotificationDelivery d
           SET d.subject = NULL,
               d.htmlBody = NULL,
               d.plainBody = NULL,
               d.textBody = NULL
         WHERE d.status = 'FAILED'
           AND d.failedAt < :cutoff
           AND (d.subject IS NOT NULL
                OR d.htmlBody IS NOT NULL
                OR d.plainBody IS NOT NULL
                OR d.textBody IS NOT NULL)
        """
    )
    fun scrubBodiesForFailedBefore(@Param("cutoff") cutoff: Instant): Int
}
