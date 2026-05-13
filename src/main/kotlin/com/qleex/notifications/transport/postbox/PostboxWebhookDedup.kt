package com.qleex.notifications.transport.postbox

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.PostLoad
import jakarta.persistence.PostPersist
import jakarta.persistence.Table
import jakarta.persistence.Transient
import org.springframework.data.domain.Persistable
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
 * Why [Persistable] with a `@Transient var isNewEntity`: the `@Id` is supplied by the
 * caller (not auto-generated), so Spring Data JPA's default `isNew()` check (id == null)
 * returns false on every save(). That would route through `EntityManager.merge()`, which
 * is UPDATE-or-INSERT — defeating the dedup invariant (duplicate events silently UPDATE
 * the existing row instead of throwing). With this override `save()` always routes through
 * `persist()`, which throws `DataIntegrityViolationException` on PK conflict — the failure
 * mode the controller relies on for HTTP 204 on replay. Caught by
 * `PostboxWebhookIdempotencyTest` against the real Postgres unique constraint.
 *
 * Cleanup runs daily at 05:00 via [PostboxWebhookDedupCleanupScheduler] and deletes rows
 * where `cleanup_after < now()`.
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
) : Persistable<String> {

    @Transient
    private var isNewEntity: Boolean = true

    override fun getId(): String = eventKey

    override fun isNew(): Boolean = isNewEntity

    @PostLoad
    @PostPersist
    fun markPersisted() {
        isNewEntity = false
    }
}

@Repository
interface NotificationEmailWebhookDedupRepository :
    JpaRepository<NotificationEmailWebhookDedup, String> {

    @Modifying
    @Transactional
    @Query("DELETE FROM NotificationEmailWebhookDedup d WHERE d.cleanupAfter < :cutoff")
    fun deleteExpired(@Param("cutoff") cutoff: Instant): Int
}
