package com.qleex.notifications.transport

import com.qleex.notifications.delivery.DeliveryResult
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.Locale

/**
 * Phase C2.6 — extracted from LifecycleEmailService 600-LoC monolith.
 *
 * Campaign-review decision notifications for admins. Pair of mails
 * (approved + rejected) fired from the email-campaign review workflow.
 * Both target the admin role with `campaign-review-{approved,rejected}-admin`
 * templates; `reviewNotes` is optional in both.
 */
@Component
class CampaignReviewEmailHandler(private val pipeline: EmailSendPipeline) {

    fun sendCampaignReviewApproved(
        to: String,
        locale: Locale,
        campaignTitle: String,
        approverName: String,
        approvedAt: Instant,
        reviewNotes: String?,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        val extras = mutableMapOf<String, Any?>(
            "campaignTitle" to campaignTitle,
            "approverName" to approverName,
            "approvedAt" to pipeline.formatDateTime(approvedAt, locale),
            "ctaUrl" to ctaUrl,
            "ctaLabel" to (if (isRu) "Открыть кампанию" else "Open campaign"),
        )
        if (!reviewNotes.isNullOrBlank()) extras["reviewNotes"] = reviewNotes
        return pipeline.send(
            template = "campaign-review-approved-admin",
            to = to,
            locale = locale,
            eventType = "CAMPAIGN_REVIEW_APPROVED_ADMIN",
            extras = extras,
        )
    }

    fun sendCampaignReviewRejected(
        to: String,
        locale: Locale,
        campaignTitle: String,
        reviewerName: String,
        reviewedAt: Instant,
        reviewNotes: String?,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        val extras = mutableMapOf<String, Any?>(
            "campaignTitle" to campaignTitle,
            "reviewerName" to reviewerName,
            "reviewedAt" to pipeline.formatDateTime(reviewedAt, locale),
            "ctaUrl" to ctaUrl,
            "ctaLabel" to (if (isRu) "Доработать" else "Edit campaign"),
        )
        if (!reviewNotes.isNullOrBlank()) extras["reviewNotes"] = reviewNotes
        return pipeline.send(
            template = "campaign-review-rejected-admin",
            to = to,
            locale = locale,
            eventType = "CAMPAIGN_REVIEW_REJECTED_ADMIN",
            extras = extras,
        )
    }
}
