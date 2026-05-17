package com.qleex.notifications.campaigns

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * PR-§11.5 — DTO surface for the admin email-campaign management API.
 *
 * `audienceFilter` is a free-form JSON string at the entity layer (JSONB
 * column). B2 introduces the typed `AudienceSpec` Kotlin shape and a
 * validator that round-trips it through Jackson; for B1 we accept any
 * valid JSON object string.
 */

data class CreateEmailCampaignRequest(
    @field:NotBlank @field:Size(max = 200) val title: String,
    @field:NotBlank @field:Size(max = 200) val subject: String,
    /** Raw HTML — server sanitises via [CampaignBodySanitizer] before persistence. */
    @field:NotBlank @field:Size(max = 1_000_000) val bodyHtml: String,
    /** JSON object string — validated as well-formed JSON; semantics deferred to B2. */
    val audienceFilter: String = "{}",
    /** Optional idempotency key for double-submit protection. */
    val idempotencyKey: UUID? = null,
)

data class UpdateEmailCampaignRequest(
    @field:Size(max = 200) val title: String? = null,
    @field:Size(max = 200) val subject: String? = null,
    @field:Size(max = 1_000_000) val bodyHtml: String? = null,
    val audienceFilter: String? = null,
)

/**
 * PR-§11.5 B3 — `/schedule` request body. [reason] is required because
 * MANAGE_EMAIL_CAMPAIGNS is in [com.qleex.security.Permission.DANGEROUS_PERMISSIONS]
 * — operators must document intent for the audit chain (a 10k-recipient
 * blast is high blast-radius, the audit row's metadata must answer
 * "why was this sent" in post-mortem queries).
 */
data class ScheduleCampaignRequest(
    val scheduledAt: Instant,
    @field:jakarta.validation.constraints.NotBlank
    @field:jakarta.validation.constraints.Size(max = 1000)
    val reason: String,
)

/**
 * PR-§11.5 B3 — common shape for /cancel / /pause / /resume bodies.
 * Same forensic-trail requirement as [ScheduleCampaignRequest]: every
 * state transition on a campaign is dangerous-write and must carry a
 * reason in the audit row.
 */
data class CampaignTransitionRequest(
    @field:jakarta.validation.constraints.NotBlank
    @field:jakarta.validation.constraints.Size(max = 1000)
    val reason: String,
)

/**
 * PR-§11.5 B2 — `/preview` response. [audienceSize] is the real
 * count regardless of [cap]; [capWarning] flags exceedance so the UI
 * can prompt the operator to refine filters before /schedule (B3 will
 * refuse 422). [sampleMaskedEmails] is up to 10 newest-signup emails
 * masked `a***@example.com` for sanity-check, never plaintext.
 */
data class AudiencePreviewDto(
    val audienceSize: Long,
    val sampleMaskedEmails: List<String>,
    val capWarning: Boolean,
    val cap: Int,
)

data class EmailCampaignDto(
    val id: UUID,
    val title: String,
    val subject: String,
    /** Server returns the SANITISED form — what would actually ship. */
    val bodyHtml: String,
    val audienceFilter: String,
    val status: EmailCampaignStatus,
    val scheduledAt: Instant?,
    val startedAt: Instant?,
    val completedAt: Instant?,
    val audienceSize: Long,
    val deliveredCount: Long,
    val bounceCount: Long,
    val complaintCount: Long,
    val createdByEmail: String,
    val createdByRole: String,
    /** V56 — UUID of the approver. NULL = "needs review". */
    val approvedByUserId: UUID?,
    /** V56 — timestamp of the most recent approval. NULL = "needs review". */
    val approvedAt: Instant?,
    /** V56 — operator-supplied notes from /approve or /reject (latest). */
    val reviewNotes: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        fun from(c: EmailCampaign) = EmailCampaignDto(
            id = c.id,
            title = c.title,
            subject = c.subject,
            bodyHtml = c.bodyHtmlSanitized,
            audienceFilter = c.audienceFilter,
            status = c.status,
            scheduledAt = c.scheduledAt,
            startedAt = c.startedAt,
            completedAt = c.completedAt,
            audienceSize = c.audienceSize,
            deliveredCount = c.deliveredCount,
            bounceCount = c.bounceCount,
            complaintCount = c.complaintCount,
            createdByEmail = c.createdByEmailSnapshot,
            createdByRole = c.createdByRoleSnapshot,
            approvedByUserId = c.approvedByUser?.id,
            approvedAt = c.approvedAt,
            reviewNotes = c.reviewNotes,
            createdAt = c.createdAt,
            updatedAt = c.updatedAt,
        )
    }
}
