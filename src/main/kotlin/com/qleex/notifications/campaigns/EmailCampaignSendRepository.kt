package com.qleex.notifications.campaigns

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import java.time.Instant
import java.util.UUID

@Repository
interface EmailCampaignSendRepository : JpaRepository<EmailCampaignSend, UUID> {
    fun countByCampaignIdAndStatus(campaignId: UUID, status: EmailCampaignSendStatus): Long
    fun existsByCampaignIdAndUserId(campaignId: UUID, userId: UUID): Boolean

    /**
     * Sliding-window evidence-count for the auto-pauser. Returns three
     * counters within `(since, now]`:
     *  - `sent`      — provider-accepted sends (positive evidence)
     *  - `bounce`    — `failed_at` set with `last_error='hard_bounce'`
     *  - `complaint` — `failed_at` set with `last_error='complaint'`
     *
     * The denominator for the window ratio is `sent + bounce + complaint`
     * (total post-acceptance events observed in the window). A bounce
     * within the window for a send that happened earlier is included
     * because the event itself is new evidence the system has just seen.
     *
     * Uses the partial index `idx_notification_deliveries_campaign_id`?
     * — NO: this query is on `email_campaign_sends`, which only has a
     * composite UNIQUE on `(campaign_id, user_id)`. For correctness this
     * query reads the full row by campaign_id; PostgreSQL uses the
     * uniqueness index for the campaign_id filter. Add a partial index
     * if scan time becomes a hotspot (B3c follow-up — not P0 because
     * a campaign's send-row count is bounded by its audience_cap).
     */
    @Query(
        """
        SELECT new com.qleex.notifications.campaigns.WindowEventCounts(
            COUNT(CASE WHEN s.sentAt > :since THEN 1 ELSE NULL END),
            COUNT(CASE WHEN s.failedAt > :since AND s.lastError = 'hard_bounce' THEN 1 ELSE NULL END),
            COUNT(CASE WHEN s.failedAt > :since AND s.lastError = 'complaint' THEN 1 ELSE NULL END)
        )
        FROM EmailCampaignSend s
        WHERE s.campaign.id = :campaignId
          AND (s.sentAt > :since OR s.failedAt > :since)
        """,
    )
    fun countWindowEvents(
        @Param("campaignId") campaignId: UUID,
        @Param("since") since: Instant,
    ): WindowEventCounts
}

/**
 * Snapshot of recent-window auto-pause evidence for a single campaign.
 *
 * - [sent]      — provider-accepted sends recorded in the window.
 * - [bounce]    — hard-bounce events recorded in the window.
 * - [complaint] — complaint events recorded in the window.
 *
 * Constructor expression target — JPQL fills these via positional args
 * matching the SELECT clause of [EmailCampaignSendRepository.countWindowEvents].
 */
data class WindowEventCounts(
    val sent: Long,
    val bounce: Long,
    val complaint: Long,
) {
    /** Total evidence in the window — denominator for the window ratio. */
    val total: Long get() = sent + bounce + complaint
}
