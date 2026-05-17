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
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

/**
 * Admin-driven marketing campaign — PR-§11.5.
 *
 * Lifecycle governed by [EmailCampaignStatus]. Audience snapshot lives in
 * the sibling `email_campaign_sends` table (per-recipient rows inserted
 * inside the same TX that flips DRAFT → SCHEDULED, decision H1).
 *
 * The [bodyHtmlSanitized] column stores the OWASP-cleaned form
 * (jsoup `Safelist`) — sanitisation happens ON WRITE in
 * `EmailCampaignService.create/update`. Rendering at send time uses
 * Thymeleaf `th:utext` on this field, defence-in-depth against a future
 * sanitiser bug.
 *
 * The denormalised [createdByEmailSnapshot] / [createdByRoleSnapshot]
 * columns preserve operator identity for the V25 audit-chain even after
 * the FK [createdByUser] nulls out (admin departure).
 */
@Entity
@Table(name = "email_campaigns")
class EmailCampaign(
    @Column(nullable = false, length = 200)
    var title: String,

    @Column(nullable = false, length = 200)
    var subject: String,

    @Column(name = "body_html_sanitized", nullable = false, columnDefinition = "TEXT")
    var bodyHtmlSanitized: String,

    @Column(name = "audience_filter", nullable = false, columnDefinition = "jsonb")
    @JdbcTypeCode(SqlTypes.JSON)
    var audienceFilter: String = "{}",

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: EmailCampaignStatus = EmailCampaignStatus.DRAFT,

    @Column(name = "scheduled_at")
    var scheduledAt: Instant? = null,

    @Column(name = "started_at")
    var startedAt: Instant? = null,

    @Column(name = "completed_at")
    var completedAt: Instant? = null,

    @Column(name = "idempotency_key", unique = true)
    var idempotencyKey: UUID? = null,

    @Column(name = "audience_size", nullable = false)
    var audienceSize: Long = 0L,

    @Column(name = "delivered_count", nullable = false)
    var deliveredCount: Long = 0L,

    @Column(name = "bounce_count", nullable = false)
    var bounceCount: Long = 0L,

    @Column(name = "complaint_count", nullable = false)
    var complaintCount: Long = 0L,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by_user_id")
    var createdByUser: User? = null,

    @Column(name = "created_by_email_snapshot", nullable = false)
    var createdByEmailSnapshot: String,

    @Column(name = "created_by_role_snapshot", nullable = false)
    var createdByRoleSnapshot: String,

    // V56 — two-operator approval. NULL on DRAFT means "needs review".
    // `/approve` sets all three. `/reject` clears them + sets review_notes.
    // `/schedule` rejects 409 if approved_by_user_id is NULL.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "approved_by_user_id")
    var approvedByUser: User? = null,

    @Column(name = "approved_at")
    var approvedAt: Instant? = null,

    @Column(name = "review_notes", columnDefinition = "TEXT")
    var reviewNotes: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @Column(nullable = false, updatable = false)
    val id: UUID = UUID.randomUUID(),
)
