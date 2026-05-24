package com.qleex.audit.chain

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tag
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * Daily ops health-check on the audit-chain protection layer.
 *
 * The W3 design assumes three pg-level safeguards stay enabled:
 *   1. ROW LEVEL SECURITY on audit_events (rolrowsecurity)
 *   2. FORCE ROW LEVEL SECURITY (relforcerowsecurity)
 *   3. The hash-chain BEFORE INSERT trigger (tgenabled <> 'D')
 *
 * Any one of those silently disabled bypasses the tamper-evidence —
 * an op with table-owner privilege could `ALTER TABLE ... DISABLE
 * TRIGGER` and the failure mode would only surface at the next
 * weekly verifier run (or never, if the same op also flagged the
 * affected rows as legitimate after the fact).
 *
 * This gauge polls pg_class + pg_trigger every 24h and exposes:
 *   audit_chain.protection.state{type="rls"|"force_rls"|"trigger"}  0|1
 *
 * The Prometheus rule `AuditChainProtectionDisabled` (W5.6) fires
 * critical the moment any of these drops below 1. Combined with
 * pg_event_trigger logging at the deploy boundary, accidental
 * disablement is detected within hours.
 *
 * The gauge value is 0 (BAD) by default until the first poll
 * succeeds — Spring boot startup -> first @Scheduled fire is ≤24h,
 * intentionally short to avoid a long blind window after deploys.
 *
 * Wired through [ScheduledJobExecutor] (W3.9 part 1 follow-up):
 * `@Transactional(readOnly = true)` opens the read-only TX on the
 * @Scheduled entrypoint; the executor runs synchronously inside that
 * TX. Two pods racing to update the same atomic gauges is benign
 * (idempotent reads of the same pg_class row), but the singleton
 * lock cuts the duplicate query cost in half.
 */
@Component
class AuditChainHealthGauge(
    private val em: EntityManager,
    private val executor: ScheduledJobExecutor,
    meterRegistry: MeterRegistry,
    private val securityIncidentNotifier: com.qleex.notifications.SecurityIncidentNotifier,
    private val clock: java.time.Clock,
) {
    private val log = LoggerFactory.getLogger(AuditChainHealthGauge::class.java)

    private val rlsEnabled = AtomicInteger(0)
    private val forceRlsEnabled = AtomicInteger(0)
    private val triggerEnabled = AtomicInteger(0)

    init {
        meterRegistry.gauge(
            "audit_chain.protection.state",
            listOf(Tag.of("type", "rls")),
            rlsEnabled,
        ) { it.get().toDouble() }

        meterRegistry.gauge(
            "audit_chain.protection.state",
            listOf(Tag.of("type", "force_rls")),
            forceRlsEnabled,
        ) { it.get().toDouble() }

        meterRegistry.gauge(
            "audit_chain.protection.state",
            listOf(Tag.of("type", "trigger")),
            triggerEnabled,
        ) { it.get().toDouble() }
    }

    /**
     * F14: prime the gauges on startup. Without this, the @Scheduled
     * fire window (next 04:30 UTC) leaves a blind period of up to ~24h
     * where the gauges read 0 and the Prometheus rule
     * `AuditChainProtectionDisabled` would fire spurious criticals on
     * a freshly-deployed pod. ApplicationReadyEvent ensures we poll
     * once Spring + DataSource are fully initialised; failures fall
     * back to the same try/catch path (gauges keep last-known state).
     */
    @EventListener(ApplicationReadyEvent::class)
    @Transactional(readOnly = true)
    fun primeOnStartup() {
        runCatching { pollProtectionState() }
            .onFailure { log.warn("[audit-chain-health] startup prime failed: {}", it.message) }
    }

    /**
     * Daily 04:30 UTC (after the 04:00 weekly verifier — staggered to
     * avoid contention on the same lock-namespace).
     */
    @Scheduled(cron = "0 30 4 * * *", zone = "UTC")
    @Transactional(readOnly = true)
    fun pollProtectionState() {
        executor.execute(
            JobConfig(
                name = "audit-chain-health-poll",
                lockLease = Duration.ofMinutes(2),
                jobCategory = JobCategory.GENERAL,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            try {
                // pg_class.relrowsecurity = ENABLE ROW LEVEL SECURITY
                // pg_class.relforcerowsecurity = FORCE ROW LEVEL SECURITY
                val classRow = em.createNativeQuery(
                    """
                    SELECT relrowsecurity, relforcerowsecurity
                      FROM pg_class
                     WHERE oid = 'public.audit_events'::regclass
                    """.trimIndent()
                ).singleResult as Array<*>

                rlsEnabled.set(if (classRow[0] as Boolean) 1 else 0)
                forceRlsEnabled.set(if (classRow[1] as Boolean) 1 else 0)

                // pg_trigger.tgenabled: 'O' = enabled (origin/local writes),
                // 'D' = disabled, 'R' = replica only, 'A' = always.
                // 'O' is the post-V25 expected value; 'D' is the failure mode.
                val triggerEnabledChar = em.createNativeQuery(
                    """
                    SELECT tgenabled
                      FROM pg_trigger
                     WHERE tgrelid = 'public.audit_events'::regclass
                       AND tgname = 'audit_events_hash_chain_trigger'
                    """.trimIndent()
                ).singleResult as Char

                // F15: positive enumeration — only 'O' (origin/local) and 'A' (always)
                // mean the trigger fires for application writes. 'R' (replica-only)
                // would silently disable the trigger on the primary; the previous
                // `!= 'D'` check would still report 1 in that case and miss the alert.
                triggerEnabled.set(if (triggerEnabledChar == 'O' || triggerEnabledChar == 'A') 1 else 0)

                log.info(
                    "[audit-chain-health] rls={} force_rls={} trigger={}",
                    rlsEnabled.get(), forceRlsEnabled.get(), triggerEnabled.get(),
                )

                // INFO log doubles as health-check evidence in case the
                // metrics endpoint is unreachable.
                if (rlsEnabled.get() == 0 || forceRlsEnabled.get() == 0 || triggerEnabled.get() == 0) {
                    log.error(
                        "[audit-chain-health] CRITICAL: tamper-evidence layer compromised — " +
                            "rls={} force_rls={} trigger={} — see docs/runbooks/audit-chain-failover.md",
                        rlsEnabled.get(), forceRlsEnabled.get(), triggerEnabled.get(),
                    )
                    // Fire security-incident-admin (previously dead send path).
                    // 60-min dedup inside the notifier prevents alert-storm if
                    // the condition persists across consecutive daily polls.
                    runCatching {
                        securityIncidentNotifier.notify(
                            incidentKey = buildString {
                                append("audit-chain")
                                if (rlsEnabled.get() == 0) append("-rls-off")
                                if (forceRlsEnabled.get() == 0) append("-force-rls-off")
                                if (triggerEnabled.get() == 0) append("-trigger-off")
                            },
                            incidentType = "AUDIT_CHAIN_TAMPER_EVIDENCE_COMPROMISED",
                            severity = "CRITICAL",
                            detectedAt = java.time.Instant.now(clock),
                        )
                    }.onFailure {
                        log.warn("[audit-chain-health] security-incident notification failed: {}", it.message)
                    }
                }
            } catch (e: Exception) {
                log.error("[audit-chain-health] poll failed: {}", e.message, e)
                // Leave the gauges at their last known state — a partial
                // outage shouldn't fire the Prometheus alert spuriously.
                // Inner-catch (CONTINUE_PER_ITEM) keeps the executor's
                // run record as Completed rather than Failed; the
                // Prometheus rule on the gauge value is the alerting
                // path, not the executor's failure counter.
            }
        }
    }
}
