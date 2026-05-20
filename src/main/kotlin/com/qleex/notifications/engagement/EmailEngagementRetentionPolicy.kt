package com.qleex.notifications.engagement

import com.qleex.retention.RetentionPolicy
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * B1 — 152-ФЗ retention for `notification_email_engagement`.
 *
 * The table stores per-event Postbox engagement (OPEN / CLICK / DELIVERY) only
 * for recipients who have ANALYTICS consent at webhook time. Rows carry
 * `userId`, `userAgentShort`, `countryCode` — all personal data under 152-ФЗ /
 * Roskomnadzor guidance. The privacy contract in [EmailEngagement] KDoc commits
 * to 90-day retention, but the cleanup hook was never wired: the repository's
 * `deleteOlderThan` method existed since V38 yet no `RetentionPolicy` bean
 * called it.
 *
 * Result before this policy: unbounded growth. Tracked in audit doc as B1
 * (BLOCKER, [CLOSED in WAVE 1d]).
 *
 * Default window: 90 days, override via `app.email.engagement.retention-days`.
 * Matches the privacy-contract comment in [EmailEngagement] so the property
 * default and the documented commitment cannot drift independently.
 */
@Component
class EmailEngagementRetentionPolicy(
    private val repository: EmailEngagementRepository,
    @Value("\${app.email.engagement.retention-days:90}") private val retentionDays: Long,
) : RetentionPolicy {

    override val name: String = "email_engagement"

    override fun cleanup(now: Instant): Int =
        repository.deleteOlderThan(now.minus(retentionDays, ChronoUnit.DAYS))
}
