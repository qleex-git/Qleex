package com.qleex.notifications.transport.postbox

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Idempotency log for Postbox webhook events. The PK is a deterministic key built from the
 * (provider_message_id, event_type, occurred_at) triplet — Postbox guarantees these stay
 * stable across retries within its 7-day window.
 *
 * The webhook controller inserts a row INSIDE the same transaction as the state mutation it
 * triggers (`NotificationDelivery.status` flip / `NotificationCategoryOptOut` write /
 * `notification_email_engagement` row). A duplicate event hits the PK constraint and the
 * transaction rolls back: caller turns that into a 204 No Content with no work done.
 *
 * Cleanup runs on a 30-min cadence and deletes rows where `cleanup_after < now()`.
 */
@Entity
@Table(name = "notification_email_webhook_dedup")
class NotificationEmailWebhookDedup(
    @Id
    @Column(name = "event_key")
    val eventKey: String,

    @Column(name = "provider_message_id", nullable = false)
    val providerMessageId: String,

    @Column(name = "event_type", nullable = false)
    val eventType: String,

    @Column(name = "occurred_at", nullable = false)
    val occurredAt: Instant,

    @Column(name = "received_at", nullable = false)
    val receivedAt: Instant = Instant.now(),

    @Column(name = "cleanup_after", nullable = false)
    val cleanupAfter: Instant,
)

@Repository
interface NotificationEmailWebhookDedupRepository :
    JpaRepository<NotificationEmailWebhookDedup, String> {

    @Modifying
    @Transactional
    @Query("DELETE FROM NotificationEmailWebhookDedup d WHERE d.cleanupAfter < :cutoff")
    fun deleteExpired(@Param("cutoff") cutoff: Instant): Int
}
