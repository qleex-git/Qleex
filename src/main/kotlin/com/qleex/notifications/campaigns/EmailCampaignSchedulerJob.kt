package com.qleex.notifications.campaigns

import io.micrometer.core.instrument.MeterRegistry
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Lazy
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * PR-§11.5 B3b — drives SCHEDULED campaigns into RUNNING and hands them
 * off to [EmailCampaignBatchProcessor] for the actual send loop.
 *
 * Runs on a fixed delay (default 30s, configurable via
 * `app.email.campaigns.scheduler-delay-ms`). Per tick:
 *  1. Probe for one SCHEDULED campaign whose `scheduled_at <= now()`,
 *     `FOR UPDATE SKIP LOCKED LIMIT 1` — multi-pod safe (each pod claims
 *     a different campaign).
 *  2. Flip status SCHEDULED → RUNNING, set `started_at`.
 *  3. Hand to [batchProcessor.process(campaignId)] — synchronous within
 *     this scheduler thread. The processor in turn dispatches per-recipient
 *     work onto `campaignExecutor`, paced by Guava RateLimiter.
 *  4. The processor yields after [EmailCampaignBatchProcessor.MAX_BATCHES_PER_INVOCATION]
 *     batches so other RUNNING campaigns get fair share on subsequent ticks.
 *
 * Also resumes RUNNING campaigns that were interrupted (e.g. pod restart).
 * The same scheduler probes for RUNNING campaigns with PENDING rows and
 * re-invokes the processor — crash-resume semantics.
 *
 * The master flag `app.email.campaigns.enabled` short-circuits the tick
 * — when off, the scheduler does nothing (ship-dark posture).
 */
@Component
class EmailCampaignSchedulerJob(
    private val campaignRepository: EmailCampaignRepository,
    private val batchProcessor: EmailCampaignBatchProcessor,
    private val campaignsProperties: EmailCampaignsProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @PersistenceContext private val em: EntityManager,
) {
    private val log = LoggerFactory.getLogger(EmailCampaignSchedulerJob::class.java)

    /**
     * Self-injected proxy reference. Required so the @Transactional advice
     * on [pickAndPromoteOrResume] fires — `this.method()` from inside
     * [tick] bypasses the AOP proxy. `@Lazy` breaks the constructor-
     * injection cycle. See B3c review HIGH.
     */
    @Autowired
    @Lazy
    private lateinit var self: EmailCampaignSchedulerJob

    /**
     * Single-thread tick. Picks at most one campaign per invocation to
     * avoid one slow campaign starving others — the next tick gives the
     * next campaign its slice.
     */
    @Scheduled(fixedDelayString = "\${app.email.campaigns.scheduler-delay-ms:30000}")
    fun tick() {
        if (!campaignsProperties.enabled) return

        // Routed via `self` so @Transactional on pickAndPromoteOrResume
        // actually fires — internal call would auto-commit the SELECT +
        // UPDATE separately, breaking the multi-pod claim guarantee.
        val campaignId = self.pickAndPromoteOrResume() ?: return
        try {
            meterRegistry.counter(METRIC_PROCESSED, "phase", "start").increment()
            batchProcessor.process(campaignId)
            meterRegistry.counter(METRIC_PROCESSED, "phase", "end").increment()
        } catch (e: Exception) {
            log.error("campaign={} scheduler tick failed: {}", campaignId, e.message, e)
            meterRegistry.counter(METRIC_PROCESSED, "phase", "error").increment()
        }
    }

    /**
     * Race-safe single-campaign pickup. Two paths:
     *  - SCHEDULED + past-due: claim, flip to RUNNING, return id.
     *  - RUNNING + has PENDING rows: resume (crash-recovery), return id.
     *
     * `FOR UPDATE SKIP LOCKED LIMIT 1` keeps this multi-pod safe — pod-A
     * sees one row locked, pod-B sees the next.
     */
    @Transactional
    fun pickAndPromoteOrResume(): UUID? {
        val now = Instant.now(clock)

        // Path 1: a fresh SCHEDULED campaign that's now due.
        val scheduledSql = """
            SELECT id FROM email_campaigns
            WHERE status = 'SCHEDULED' AND scheduled_at <= ?
            ORDER BY scheduled_at ASC
            LIMIT 1
            FOR UPDATE SKIP LOCKED
        """.trimIndent()
        val scheduledQ = em.createNativeQuery(scheduledSql)
        scheduledQ.setParameter(1, java.sql.Timestamp.from(now))
        val scheduledId = scheduledQ.resultList.firstOrNull()?.toUuid()
        if (scheduledId != null) {
            // Flip SCHEDULED → RUNNING. The row is locked from the SELECT above
            // until this TX commits.
            //
            // `started_at = COALESCE(started_at, ?)` preserves the original
            // first-RUNNING timestamp across pause→resume cycles (the
            // kotlin-reviewer MED-2 part C fix). Without COALESCE, every
            // /resume → next tick overwrites started_at, making campaign-
            // duration audit metrics inaccurate.
            em.createNativeQuery(
                "UPDATE email_campaigns SET status='RUNNING', " +
                    "started_at = COALESCE(started_at, ?), updated_at=? WHERE id=?",
            ).apply {
                setParameter(1, java.sql.Timestamp.from(now))
                setParameter(2, java.sql.Timestamp.from(now))
                setParameter(3, scheduledId)
            }.executeUpdate()
            log.info("campaign={} promoted SCHEDULED → RUNNING", scheduledId)
            return scheduledId
        }

        // Path 2: a RUNNING campaign with pending rows — pod-restart resume.
        val resumeSql = """
            SELECT c.id FROM email_campaigns c
            WHERE c.status = 'RUNNING'
              AND EXISTS (SELECT 1 FROM email_campaign_sends s
                          WHERE s.campaign_id = c.id AND s.status = 'PENDING')
            ORDER BY c.started_at ASC NULLS LAST
            LIMIT 1
            FOR UPDATE SKIP LOCKED
        """.trimIndent()
        val resumeId = em.createNativeQuery(resumeSql).resultList.firstOrNull()?.toUuid()
        if (resumeId != null) {
            log.info("campaign={} resuming RUNNING (crash-recovery / yielded batch)", resumeId)
        }
        return resumeId
    }

    private fun Any.toUuid(): UUID? = when (this) {
        is UUID -> this
        is String -> UUID.fromString(this)
        else -> null
    }

    companion object {
        /** Counter for scheduler-tick outcomes. Tags: `phase`. */
        const val METRIC_PROCESSED: String = "notification.email.campaign.scheduler"
    }
}
