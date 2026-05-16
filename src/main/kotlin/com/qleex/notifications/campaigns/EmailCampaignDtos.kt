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
 * PR-§11.5 B3 — `/schedule` request body. Single field: [scheduledAt].
 * Service refuses 409 if it is in the past or the campaign is not DRAFT.
 */
data class ScheduleCampaignRequest(
    val scheduledAt: Instant,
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
    val audienceSize: Int,
    val deliveredCount: Int,
    val bounceCount: Int,
    val complaintCount: Int,
    val createdByEmail: String,
    val createdByRole: String,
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
            createdAt = c.createdAt,
            updatedAt = c.updatedAt,
        )
    }
}
