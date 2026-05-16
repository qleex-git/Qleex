package com.qleex.notifications.campaigns

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.binder.MeterBinder
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * PR-§11.5 B3c — `notification.email.campaign.pending_queue_depth` gauge.
 *
 * Reports the total count of `email_campaign_sends` rows in PENDING
 * status across ALL campaigns. Operators alert on:
 *  - Sudden spike → multiple campaigns scheduled too close together,
 *    worker can't keep up.
 *  - Slow drain (e.g. 10k stuck for >5 min) → worker stalled or campaign
 *    paused; check `EMAIL_CAMPAIGN_AUTO_PAUSED` audit events.
 *
 * Single global gauge — per-campaign cardinality would be unbounded
 * (one new tag per campaign created). The audit log + per-campaign
 * SQL (in the runbook) are the per-campaign view.
 */
@Component
class EmailCampaignQueueDepthGauge(
    private val meterRegistry: MeterRegistry,
    @PersistenceContext private val em: EntityManager,
) : MeterBinder {
    private val log = LoggerFactory.getLogger(EmailCampaignQueueDepthGauge::class.java)

    override fun bindTo(registry: MeterRegistry) {
        registry.gauge(METRIC_NAME, this) { _ -> pendingCount().toDouble() }
    }

    fun pendingCount(): Long = try {
        val q = em.createNativeQuery(
            "SELECT COUNT(*) FROM email_campaign_sends WHERE status = 'PENDING'",
        )
        (q.singleResult as Number).toLong()
    } catch (e: Exception) {
        log.warn("queue-depth gauge query failed: {}", e.message)
        0L
    }

    companion object {
        const val METRIC_NAME: String = "notification.email.campaign.pending_queue_depth"
    }
}
