package com.qleex.notifications.campaigns

import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * Per-recipient send-row — PR-§11.5.
 *
 * Inserted at SCHEDULE time (one row per resolved user_id, status='PENDING')
 * inside the same TX that flips campaign DRAFT → SCHEDULED. Doubles as
 * worklist (worker picks `WHERE status='PENDING' FOR UPDATE SKIP LOCKED`)
 * and idempotency table (UNIQUE constraint on `(campaign_id, user_id)`).
 *
 * Status transitions are strictly forward (no return to PENDING after a
 * terminal state). The worker increments [attemptCount] before calling
 * the provider; retries within [EmailCampaignsProperties.maxAttempts]
 * leave the row in PENDING with a non-empty [lastError].
 */
@Entity
@Table(name = "email_campaign_sends")
class EmailCampaignSend(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "campaign_id", nullable = false)
    val campaign: EmailCampaign,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: EmailCampaignSendStatus = EmailCampaignSendStatus.PENDING,

    @Column(name = "attempt_count", nullable = false)
    var attemptCount: Long = 0L,

    @Column(name = "last_error", columnDefinition = "TEXT")
    var lastError: String? = null,

    @Column(name = "sent_at")
    var sentAt: Instant? = null,

    @Column(name = "failed_at")
    var failedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @Column(nullable = false, updatable = false)
    val id: UUID = UUID.randomUUID(),
)
