package com.qleex.notifications

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.entity.EmailSuppression
import com.qleex.notifications.repository.EmailSuppressionRepository
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tag
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

/**
 * PR-28 §10.4 — sender-reputation early-warning gauge.
 *
 * Suppression-list growth is the leading indicator of a reputation
 * problem: hard bounces and complaints lag the actual issue by minutes
 * to hours, but they land in our table BEFORE the bounce-rate dashboard
 * crosses the alerting threshold (which needs a meaningful denominator
 * of recent sends and is therefore noisy on low-volume hours). Watching
 * the rate of *new* suppressions catches the same signal sooner.
 *
 * Three gauges, all 1-hour rolling-window counts:
 *
 *   notification.email.suppression.growth_rate_1h{reason="HARD_BOUNCE"}
 *   notification.email.suppression.growth_rate_1h{reason="COMPLAINT"}
 *   notification.email.suppression.growth_rate_1h{reason="MANUAL"}
 *
 * The Prometheus alert (defined in `infra/terraform/modules/postbox/`)
 * pages on:
 *
 *   sum(rate of new HARD_BOUNCE rows over 1h) > 50    →  warn
 *   sum(rate of new HARD_BOUNCE rows over 1h) > 200   →  critical (page)
 *
 * Distinguishing reason matters operationally:
 *   * HARD_BOUNCE spike — a domain or IP just got demoted by an inbox
 *     provider; check Postmaster Tools dashboards for the domain in
 *     question, consider DKIM / SPF / DMARC drift.
 *   * COMPLAINT spike — content / send-pattern problem (recipients
 *     mark us as spam); review recent template changes + send cadence.
 *   * MANUAL spike — operator action (152-ФЗ batch unsubscribe or
 *     incident response); usually intentional, but spike-vs-baseline
 *     catches a misclick.
 *
 * Update cadence: every 60 s via [@Scheduled]. The gauge query is
 * `count(*) WHERE created_at >= now()-1h` against the existing
 * `idx_email_suppression_created_at` index — sub-millisecond regardless
 * of suppression-list size. Per-scrape gauge re-evaluation (the alternative
 * lambda-on-gauge pattern) would re-query on every Prometheus scrape
 * (15 s); the @Scheduled approach amortises the read across scrapes
 * for a 4× DB-load reduction with no observability cost (the alert
 * window is 1 h — 60 s gauge staleness is irrelevant).
 *
 * Wired through [ScheduledJobExecutor] (singleton lock + audit log) so
 * two pods racing to update the same atomic gauges don't double-count
 * the DB read.
 *
 * Bootstrap: [@EventListener(ApplicationReadyEvent)] primes the gauges
 * on startup so a freshly-deployed pod doesn't show 0 for the first
 * minute (which would clear any existing alert state on the dashboard).
 */
@Component
class EmailSuppressionGrowthGauge(
    private val repository: EmailSuppressionRepository,
    private val executor: ScheduledJobExecutor,
    private val clock: Clock,
    meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(EmailSuppressionGrowthGauge::class.java)

    // One atomic per reason. AtomicLong (not Int) because suppression
    // count can in principle grow past Int.MAX_VALUE during a sustained
    // reputation incident — never want the gauge to silently overflow.
    private val hardBounceCount = AtomicLong(0)
    private val complaintCount = AtomicLong(0)
    private val manualCount = AtomicLong(0)

    init {
        // Register all three gauges at construction. Micrometer's
        // gauge() with a strong reference (AtomicLong) + lambda is the
        // canonical pattern for derived-state gauges that update via
        // a separate scheduled poll (matches AuditChainHealthGauge).
        meterRegistry.gauge(
            GAUGE_NAME,
            listOf(Tag.of("reason", EmailSuppression.Reason.HARD_BOUNCE.name)),
            hardBounceCount,
        ) { it.get().toDouble() }
        meterRegistry.gauge(
            GAUGE_NAME,
            listOf(Tag.of("reason", EmailSuppression.Reason.COMPLAINT.name)),
            complaintCount,
        ) { it.get().toDouble() }
        meterRegistry.gauge(
            GAUGE_NAME,
            listOf(Tag.of("reason", EmailSuppression.Reason.MANUAL.name)),
            manualCount,
        ) { it.get().toDouble() }
    }

    /**
     * Prime the gauges on startup so a freshly-deployed pod doesn't show
     * 0 for the first minute (which would briefly clear the dashboard's
     * alert state). Failures fall back to the same try/catch path as
     * the @Scheduled poll — gauges keep last-known state (0 on the
     * very first deploy).
     */
    @EventListener(ApplicationReadyEvent::class)
    @Transactional(readOnly = true)
    fun primeOnStartup() {
        runCatching { pollGrowthRates() }
            .onFailure { log.warn("[email-suppression-growth] startup prime failed: {}", it.message) }
    }

    /**
     * Every 60 s. The window is 1 h, so 60 s update cadence gives the
     * dashboard near-real-time visibility while the alert windows
     * (5 min / 1 h) absorb minor jitter.
     */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    @Transactional(readOnly = true)
    fun pollGrowthRates() {
        executor.execute(
            JobConfig(
                name = "email-suppression-growth-poll",
                lockLease = Duration.ofMinutes(1),
                jobCategory = JobCategory.GENERAL,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            try {
                val cutoff = clock.instant().minus(WINDOW)
                val newHardBounces = repository.countByReasonAndCreatedAtGreaterThanEqual(
                    EmailSuppression.Reason.HARD_BOUNCE, cutoff,
                )
                val newComplaints = repository.countByReasonAndCreatedAtGreaterThanEqual(
                    EmailSuppression.Reason.COMPLAINT, cutoff,
                )
                val newManual = repository.countByReasonAndCreatedAtGreaterThanEqual(
                    EmailSuppression.Reason.MANUAL, cutoff,
                )

                hardBounceCount.set(newHardBounces)
                complaintCount.set(newComplaints)
                manualCount.set(newManual)

                // INFO log doubles as health-check evidence in case the
                // metrics endpoint is unreachable. Includes the cutoff
                // instant so an operator correlating dashboards can see
                // exactly which 1h window the gauge represents.
                log.info(
                    "[email-suppression-growth] cutoff={} hard_bounce={} complaint={} manual={}",
                    cutoff, newHardBounces, newComplaints, newManual,
                )
            } catch (e: Exception) {
                // Leave the gauges at their last known state. A partial
                // outage (DB slow, transaction timeout) shouldn't clear
                // the alert state — that would mask an in-progress
                // reputation incident. Inner-catch (CONTINUE_PER_ITEM)
                // keeps the executor's run record as Completed rather
                // than Failed.
                log.error("[email-suppression-growth] poll failed: {}", e.message, e)
            }
        }
    }

    companion object {
        const val GAUGE_NAME = "notification.email.suppression.growth_rate_1h"

        // Match the alert window in the Prometheus rule. Centralising
        // the constant makes it auditable: a future window change in
        // one place + the rule file in another is a clear two-sided
        // edit, not a silent drift.
        private val WINDOW: Duration = Duration.ofHours(1)
    }
}
