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
     * Pauses if EITHER:
     *  - **lifetime** ratio (`count / deliveredCount`) > threshold AND
     *    `deliveredCount >= pauseThresholdMinSends` (catches drift), OR
     *  - **window** ratio (over `pauseThresholdWindowMinutes`) > threshold
     *    AND window total ≥ `pauseThresholdMinSends` (catches surges
     *    that the lifetime smoothing hides — e.g. clean 10 000 sends then
     *    sudden 200 bounces).
     *
     * Window check is skipped if `pauseThresholdWindowMinutes` is 0
     * (operator opt-out, lifetime semantic only).
     *
     * The transition is RUNNING/SCHEDULED → PAUSED only — terminal states
     * stay. Idempotent: if another thread already paused the campaign,
     * the save returns the same final state (re-running this method on a
     * PAUSED campaign no-ops on the status guard at the top).
     */
    private fun evaluateAndMaybePause(campaignId: UUID, reason: AutoPauseReason) {
        val campaign = campaignRepository.findById(campaignId).orElse(null) ?: return
        if (campaign.status != EmailCampaignStatus.RUNNING && campaign.status != EmailCampaignStatus.SCHEDULED) {
            return
        }
        val thresholdPct = when (reason) {
            AutoPauseReason.BOUNCE -> campaignsProperties.bouncePauseThresholdPercent
            AutoPauseReason.COMPLAINT -> campaignsProperties.complaintPauseThresholdPercent
        }
        val lifetime = lifetimeCheck(campaign, reason, thresholdPct)
        val window = windowCheck(campaignId, reason, thresholdPct)
        val trip = lifetime ?: window ?: return

        val from = campaign.status
        campaign.status = EmailCampaignStatus.PAUSED
        campaign.updatedAt = Instant.now(clock)
        campaignRepository.save(campaign)

        meterRegistry.counter(
            METRIC_AUTO_PAUSE,
            "reason", reason.name.lowercase(),
            "trigger", trip.trigger,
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
                    "trigger" to trip.trigger,
                    "delivered" to trip.denominator,
                    "count" to trip.numerator,
                    "percent" to trip.percent,
                    "threshold" to thresholdPct,
                    "windowMinutes" to campaignsProperties.pauseThresholdWindowMinutes,
                ),
            ),
        )
        log.warn(
            "campaign={} AUTO-PAUSED reason={} trigger={} denom={} count={} pct={}% threshold={}%",
            campaignId, reason, trip.trigger, trip.denominator, trip.numerator, trip.percent, thresholdPct,
        )
    }

    /**
     * Lifetime ratio of `count / deliveredCount` since campaign start.
     * Returns the [TripDecision] if the campaign trips, null otherwise
     * (insufficient sends or under-threshold).
     */
    private fun lifetimeCheck(
        campaign: EmailCampaign,
        reason: AutoPauseReason,
        thresholdPct: Double,
    ): TripDecision? {
        val delivered = campaign.deliveredCount
        if (delivered < campaignsProperties.pauseThresholdMinSends) return null
        val count = when (reason) {
            AutoPauseReason.BOUNCE -> campaign.bounceCount
            AutoPauseReason.COMPLAINT -> campaign.complaintCount
        }
        val pct = (count.toDouble() / delivered.toDouble()) * 100.0
        if (pct < thresholdPct) return null
        return TripDecision(trigger = "lifetime", numerator = count.toLong(), denominator = delivered.toLong(), percent = pct)
    }

    /**
     * Sliding-window ratio inside the last
     * [EmailCampaignsProperties.pauseThresholdWindowMinutes] minutes. Returns
     * the [TripDecision] if it trips, null otherwise (disabled, insufficient
     * window evidence, or under-threshold).
     */
    private fun windowCheck(
        campaignId: UUID,
        reason: AutoPauseReason,
        thresholdPct: Double,
    ): TripDecision? {
        val minutes = campaignsProperties.pauseThresholdWindowMinutes
        if (minutes <= 0) return null
        val since = Instant.now(clock).minus(java.time.Duration.ofMinutes(minutes.toLong()))
        val counts = sendRepository.countWindowEvents(campaignId, since)
        if (counts.total < campaignsProperties.pauseThresholdMinSends) return null
        val numer = when (reason) {
            AutoPauseReason.BOUNCE -> counts.bounce
            AutoPauseReason.COMPLAINT -> counts.complaint
        }
        val pct = (numer.toDouble() / counts.total.toDouble()) * 100.0
        if (pct < thresholdPct) return null
        return TripDecision(trigger = "window_${minutes}m", numerator = numer, denominator = counts.total, percent = pct)
    }

    /**
     * Encapsulates which check fired + the supporting numbers for the
     * audit-log metadata. `trigger` is one of `"lifetime"` or
     * `"window_<N>m"`.
     */
    private data class TripDecision(
        val trigger: String,
        val numerator: Long,
        val denominator: Long,
        val percent: Double,
    )

    private enum class AutoPauseReason { BOUNCE, COMPLAINT }

    companion object {
        const val METRIC_BOUNCE: String = "notification.email.campaign.bounce"
        const val METRIC_COMPLAINT: String = "notification.email.campaign.complaint"
        const val METRIC_AUTO_PAUSE: String = "notification.email.campaign.auto_pause"
    }
}
