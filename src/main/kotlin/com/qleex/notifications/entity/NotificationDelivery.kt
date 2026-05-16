package com.qleex.notifications.entity

import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "notification_deliveries")
class NotificationDelivery(
    /**
     * V55 — nullable now. Campaign sends (PR-§11.5) bypass the outbox
     * table and leave this null; the [campaignId] / [campaignSendId]
     * pair is the source link instead. DB CHECK constraint
     * `notification_deliveries_source_link_check` asserts that exactly
     * one of (outbox_event_id, campaign_id) is non-null.
     */
    @Column(name = "outbox_event_id")
    val outboxEventId: UUID?,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val channel: NotificationChannel,

    @Column(name = "event_type", nullable = false)
    val eventType: String,

    @Column(nullable = false)
    val recipient: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: DeliveryStatus = DeliveryStatus.PENDING,

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_class")
    var failureClass: FailureClass? = null,

    @Column(name = "error_message")
    var errorMessage: String? = null,

    @Column(name = "provider_message_id")
    var providerMessageId: String? = null,

    @Column(nullable = false)
    var attempts: Int = 0,

    @Column(name = "max_attempts", nullable = false)
    var maxAttempts: Int = 5,

    @Column(name = "next_retry_at")
    var nextRetryAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "sent_at")
    var sentAt: Instant? = null,

    @Column(name = "failed_at")
    var failedAt: Instant? = null,

    // F47: rendered content persisted at first-attempt time so the retry
    // processor can replay the same message on subsequent attempts. SKIPPED
    // rows leave these null; EMAIL rows carry subject/htmlBody/plainBody;
    // SMS rows carry textBody only.
    @Column(name = "subject", length = 512)
    var subject: String? = null,

    @Column(name = "html_body", columnDefinition = "TEXT")
    var htmlBody: String? = null,

    @Column(name = "plain_body", columnDefinition = "TEXT")
    var plainBody: String? = null,

    @Column(name = "text_body", columnDefinition = "TEXT")
    var textBody: String? = null,

    /**
     * PR-§11.5 B3c — links this delivery to its originating marketing
     * campaign for webhook-side counter increment + auto-pause routing.
     * NULL for non-campaign deliveries.
     */
    @Column(name = "campaign_id")
    var campaignId: UUID? = null,

    /**
     * PR-§11.5 B3c — links this delivery to the specific per-recipient
     * `email_campaign_sends` row. NULL for non-campaign deliveries. On
     * webhook bounce/complaint the AutoPauseService uses this to flip
     * the send row's status from SENT → FAILED.
     */
    @Column(name = "campaign_send_id")
    var campaignSendId: UUID? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
