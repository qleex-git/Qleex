package com.qleex.notifications.campaigns

import com.qleex.audit.AuditService
import com.qleex.notifications.entity.NotificationDelivery
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * PR-§11.5 B3c — webhook hot-path hook that:
 *  1. Atomically increments [EmailCampaign.bounceCount] / [complaintCount]
 *     when a bounce/complaint event arrives for a campaign send.
 *  2. Marks the originating [EmailCampaignSend] row as FAILED so the
 *     send tally reflects reality.
 *  3. Evaluates pause thresholds — if exceeded, transitions the campaign
 *     RUNNING/SCHEDULED → PAUSED and emits `EMAIL_CAMPAIGN_AUTO_PAUSED`.
 *
 * Called from [com.qleex.notifications.transport.postbox.PostboxWebhookEventDispatcher.applyBounceLike]
 * AFTER the delivery row + global suppression have been written. Each
 * `on*` method runs in its own REQUIRES_NEW transaction so a failure to
 * auto-pause never rolls back the suppression record (which is the
 * primary correctness goal of the webhook).
 *
 * Threshold semantics (configured via [EmailCampaignsProperties]):
 *  - `bouncePauseThresholdPercent` — default 2.0 %
 *  - `complaintPauseThresholdPercent` — default 0.1 % (Yandex SLA 0.3 %)
 *  - `pauseThresholdMinSends` — default 100, prevents trip on 1/10 bounces
 *
 * The thresholds compare against `deliveredCount` (not `audienceSize`)
 * so a campaign whose audience hasn't fully sent yet doesn't trip
 * prematurely on the first bounce.
 */
@Service
class EmailCampaignAutoPauseService(
    private val campaignRepository: EmailCampaignRepository,
    private val sendRepository: EmailCampaignSendRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    private val campaignsProperties: EmailCampaignsProperties,
) {
    private val log = LoggerFactory.getLogger(EmailCampaignAutoPauseService::class.java)

    /**
     * Apply a bounce event to its campaign (if any) and check pause.
     * No-op if the delivery is not a campaign send.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun onBounce(delivery: NotificationDelivery) {
        val campaignId = delivery.campaignId ?: return
        val sendId = delivery.campaignSendId
        campaignRepository.incrementBounceCount(campaignId)
        markSendFailed(sendId, reason = "hard_bounce")
        meterRegistry.counter(METRIC_BOUNCE, "result", "recorded").increment()
        evaluateAndMaybePause(campaignId, reason = AutoPauseReason.BOUNCE)
    }

    /**
     * Apply a complaint event to its campaign (if any) and check pause.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun onComplaint(delivery: NotificationDelivery) {
        val campaignId = delivery.campaignId ?: return
        val sendId = delivery.campaignSendId
        campaignRepository.incrementComplaintCount(campaignId)
        markSendFailed(sendId, reason = "complaint")
        meterRegistry.counter(METRIC_COMPLAINT, "result", "recorded").increment()
        evaluateAndMaybePause(campaignId, reason = AutoPauseReason.COMPLAINT)
    }

    private fun markSendFailed(sendId: UUID?, reason: String) {
        if (sendId == null) return
        val send = sendRepository.findById(sendId).orElse(null) ?: return
        // Only `SENT` (provider accepted, later bounced) and `PENDING`
        // (webhook arrived before the send row was updated to SENT) can
        // legitimately flip to FAILED here. `SUPPRESSED` / `CONSENT_DENIED`
        // / existing `FAILED` rows never had a successful provider call
        // for THIS bounce-event's message-id and stay as-is.
        if (send.status == EmailCampaignSendStatus.SENT || send.status == EmailCampaignSendStatus.PENDING) {
            send.status = EmailCampaignSendStatus.FAILED
            send.failedAt = Instant.now(clock)
            send.lastError = reason
            sendRepository.save(send)
        }
    }

    /**
     * Re-fetch the campaign (the counter increment above may have raced
     * with this read; we want the post-increment state). Refuse to pause
     * before [EmailCampaignsProperties.pauseThresholdMinSends] sends so a
     * 1/10 bounce ratio doesn't trip at 10 %.
     *
     * The transition is RUNNING/SCHEDULED → PAUSED only — terminal states
     * stay. Idempotent: if another thread already paused the campaign,
     * the JPQL UPDATE matches 0 rows and we no-op.
     */
    private fun evaluateAndMaybePause(campaignId: UUID, reason: AutoPauseReason) {
        val campaign = campaignRepository.findById(campaignId).orElse(null) ?: return
        if (campaign.status != EmailCampaignStatus.RUNNING && campaign.status != EmailCampaignStatus.SCHEDULED) {
            return
        }
        val delivered = campaign.deliveredCount
        if (delivered < campaignsProperties.pauseThresholdMinSends) {
            return
        }
        val (count, thresholdPct) = when (reason) {
            AutoPauseReason.BOUNCE -> campaign.bounceCount to campaignsProperties.bouncePauseThresholdPercent
            AutoPauseReason.COMPLAINT -> campaign.complaintCount to campaignsProperties.complaintPauseThresholdPercent
        }
        val currentPct = (count.toDouble() / delivered.toDouble()) * 100.0
        if (currentPct < thresholdPct) return

        val from = campaign.status
        campaign.status = EmailCampaignStatus.PAUSED
        campaign.updatedAt = Instant.now(clock)
        campaignRepository.save(campaign)

        meterRegistry.counter(
            METRIC_AUTO_PAUSE,
            "reason", reason.name.lowercase(),
        ).increment()

        auditService.log(
            action = "EMAIL_CAMPAIGN_AUTO_PAUSED",
            actorId = null,
            entityType = "EMAIL_CAMPAIGN",
            entityId = campaignId.toString(),
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "reason" to reason.name,
                    "from" to from.name,
                    "delivered" to delivered,
                    "count" to count,
                    "percent" to currentPct,
                    "threshold" to thresholdPct,
                ),
            ),
        )
        log.warn(
            "campaign={} AUTO-PAUSED reason={} delivered={} count={} pct={}% threshold={}%",
            campaignId, reason, delivered, count, currentPct, thresholdPct,
        )
    }

    private enum class AutoPauseReason { BOUNCE, COMPLAINT }

    companion object {
        const val METRIC_BOUNCE: String = "notification.email.campaign.bounce"
        const val METRIC_COMPLAINT: String = "notification.email.campaign.complaint"
        const val METRIC_AUTO_PAUSE: String = "notification.email.campaign.auto_pause"
    }
}
