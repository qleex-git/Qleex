package com.qleex.common.outbox

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "outbox_events")
class OutboxEvent(
    @Column(name = "aggregate_type", nullable = false)
    val aggregateType: String,

    @Column(name = "aggregate_id", nullable = false)
    val aggregateId: UUID,

    @Column(name = "event_type", nullable = false)
    val eventType: String,

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    val payload: String,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "processed_at")
    var processedAt: Instant? = null,

    /**
     * V70 — two-phase claim marker. Set in the short CLAIM transaction when a
     * processor selects this row; the claim query skips rows claimed within the
     * visibility window (see [OutboxProperties.claimVisibilityTimeoutSeconds]) so a
     * claimed-but-not-yet-processed event is not double-processed by the next tick
     * or another pod. A HANDLED failure CLEARS this back to null so the next tick retries
     * the event immediately (~5s); same-tick reprocessing is prevented by the processor's
     * per-tick attempted-id exclusion, not by keeping the claim stamped. A pod CRASH leaves
     * `claimed_at` stamped (the clear never commits), so a stale claim older than the window
     * is reclaimed — that path is crash-recovery only. On success/dead-letter the row leaves
     * the claimable set via [processedAt] / [deadLetteredAt] regardless of `claimed_at`.
     */
    @Column(name = "claimed_at")
    var claimedAt: Instant? = null,

    /**
     * Number of failed handler attempts. Bumped on each [OutboxProcessingService]
     * iteration that throws. After [DEAD_LETTER_THRESHOLD] failures the event is
     * dead-lettered (see [deadLetteredAt]) and skipped by the unprocessed query.
     */
    @Column(name = "retry_count", nullable = false)
    var retryCount: Int = 0,

    @Column(name = "last_failed_at")
    var lastFailedAt: Instant? = null,

    /**
     * Set when retry budget is exhausted. Dead-lettered events stay in the table
     * for forensics and admin inspection but are no longer fetched for processing,
     * preventing infinite retry storms (F74).
     */
    @Column(name = "dead_lettered_at")
    var deadLetteredAt: Instant? = null,

    @Column(name = "last_error", length = 512)
    var lastError: String? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
) {
    companion object {
        /**
         * Maximum number of failed attempts before an event is dead-lettered.
         * Tuned for transient downstream blips (Telegram 5xx, Redis hiccup) to
         * still resolve, while preventing a poisoned payload from being retried
         * forever.
         */
        const val DEAD_LETTER_THRESHOLD: Int = 10
    }
}
