package com.qleex.audit

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tag
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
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
 */
@Component
class AuditChainHealthGauge(
    private val em: EntityManager,
    meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(AuditChainHealthGauge::class.java)

    private val rlsEnabled       = AtomicInteger(0)
    private val forceRlsEnabled  = AtomicInteger(0)
    private val triggerEnabled   = AtomicInteger(0)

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
     * Daily 04:30 UTC (after the 04:00 weekly verifier — staggered to
     * avoid contention on the same lock-namespace).
     */
    @Scheduled(cron = "0 30 4 * * *", zone = "UTC")
    @Transactional(readOnly = true)
    fun pollProtectionState() {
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

            triggerEnabled.set(if (triggerEnabledChar != 'D') 1 else 0)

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
            }
        } catch (e: Exception) {
            log.error("[audit-chain-health] poll failed: {}", e.message, e)
            // Leave the gauges at their last known state — a partial
            // outage shouldn't fire the Prometheus alert spuriously.
        }
    }
}
