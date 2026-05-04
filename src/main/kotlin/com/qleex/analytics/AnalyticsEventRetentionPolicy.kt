package com.qleex.analytics

import com.qleex.analytics.repository.AnalyticsEventRepository
import com.qleex.retention.RetentionPolicy
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * F79 — 152-ФЗ retention for `analytics_events`.
 *
 * Rows carry `ip_address`, `user_agent`, resolved `userId`, page URLs, and
 * referrers. Per Roskomnadzor guidance an IP address is personal data; the
 * combination above plus session-volume scale (~50 events / session) means
 * unbounded retention accumulates a substantial PII set.
 *
 * Default window: 90 days. Override via `app.analytics.retention.events-days`.
 */
@Component
class AnalyticsEventRetentionPolicy(
    private val repository: AnalyticsEventRepository,
    @Value("\${app.analytics.retention.events-days:90}") private val retentionDays: Long,
) : RetentionPolicy {

    override val name: String = "analytics_events"

    override fun cleanup(now: Instant): Int =
        repository.deleteOlderThan(now.minus(retentionDays, ChronoUnit.DAYS))
}
