package com.qleex.notifications.content

import com.qleex.audit.AuditService
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * ADR 0012 §Phase 6.6 — boot-time audit emission of the active email-engine
 * configuration. Records an [EmailEngineFlag.ACTION_ENGINE_FLIPPED] entry on
 * every pod startup where the engine state differs from the Phase 0 baseline
 * (default = MJML, empty override map). The V25 hash-chain in `audit_events`
 * then preserves an immutable, ordered history of every engine-flip deploy
 * across the entire pod fleet.
 *
 * **Why @EventListener(ApplicationReadyEvent), not @PostConstruct**:
 * AuditService.log → ApplicationEventPublisher → async AuditEventWriter. At
 * @PostConstruct time the publisher's listeners may not be fully wired
 * (Spring buffers, but the chain trigger validation that fires on row
 * insert needs the full DB connection pool warmed up). ApplicationReadyEvent
 * waits for full context initialization including JPA + Hikari. Matches the
 * pattern of [com.qleex.audit.chain.AuditChainHealthGauge] +
 * [com.qleex.audit.chain.AuditHashSealScheduler] +
 * [com.qleex.notifications.EmailSuppressionGrowthGauge].
 *
 * **Why skip emission on baseline state (engine == MJML, empty overrides)**:
 * Pre-Phase-3-cutover prod runs on MJML everywhere — emitting on every boot
 * would generate ~10 audit entries per cluster restart for the dominant
 * no-op state, polluting the chain with low-signal noise. Post-cutover the
 * baseline is engine == REACT_EMAIL; flipping the baseline AND keeping the
 * `!= MJML || !overrides.isEmpty()` predicate would silently silence the
 * emitter. The chosen alternative — "differ from migration's start state" —
 * is documented as such, and Phase 4 (MJML retire) will trim this class
 * along with the rest of the engine-flag plumbing.
 *
 * **Cardinality**: ~N pods × M cluster-restarts/day. Currently ~3 pods × ~1
 * restart/day = 3 entries/day in steady state. Negligible against the
 * existing audit-table growth rate.
 *
 * **Multi-pod redundancy**: identical state from all pods on the same
 * deploy emits 3 identical entries within seconds of each other. Not a bug —
 * the chain is integrity-preserving regardless. Distributed-lock dedup
 * would add complexity for no operational gain. SRE forensics queries the
 * chain by time-range, not by uniqueness.
 */
@Component
class EmailEngineAuditEmitter(
    private val props: EmailEngineProperties,
    private val auditService: AuditService,
) {
    private val log = LoggerFactory.getLogger(EmailEngineAuditEmitter::class.java)

    @EventListener(ApplicationReadyEvent::class)
    fun emitBootSnapshot() {
        val engine = props.engine
        val overrides = props.engineByTemplate

        if (engine == EmailEngine.MJML && overrides.isEmpty()) {
            // Phase 0-3 baseline — every prod pod hits this branch. No audit
            // noise. Phase 3 cutover commit flips the default to REACT_EMAIL
            // and this branch starts firing the emission below.
            log.debug("EmailEngineAuditEmitter: baseline state (MJML default, no overrides), no audit emitted")
            return
        }

        // Hand-built JSON to avoid pulling a serializer dependency into the
        // audit-emit path. The map iteration order is the JDK's
        // `LinkedHashMap` order from Spring's @ConfigurationProperties
        // binding, which matches the order keys appear in the YAML — stable
        // enough for forensics.
        val metadata = buildMetadata(engine, overrides)

        auditService.log(
            action = EmailEngineFlag.ACTION_ENGINE_FLIPPED,
            actorId = null, // boot-time, no human/system actor; null per AuditService convention
            entityType = "email_engine_config",
            entityId = "global",
            metadata = metadata,
            reason = "Boot-time snapshot of email-engine configuration (ADR 0012 §Phase 6.6)",
        )
        log.info(
            "EmailEngineAuditEmitter: emitted EMAIL_ENGINE_FLIPPED audit entry — engine={}, overrides={}",
            engine, overrides.keys,
        )
    }

    /**
     * Build a deterministic, structurally-stable JSON payload for the audit
     * metadata column. Key order: `engine` first, `overrides` second.
     * Override-map keys are emitted in their insertion order from
     * [EmailEngineProperties.engineByTemplate].
     *
     * Encoded as a `String`, not a structured object, because the
     * `audit_events.metadata` column is `TEXT` (free-form per V25 design;
     * SRE forensics queries via `LIKE`/`->>` on PostgreSQL JSONB cast).
     * Same pattern used by every other audit-emitting site in this codebase.
     */
    private fun buildMetadata(engine: EmailEngine, overrides: Map<String, EmailEngine>): String {
        val overridesJson = overrides.entries.joinToString(separator = ",") { (k, v) ->
            """"${escapeJsonString(k)}":"${v.name}""""
        }
        return """{"engine":"${engine.name}","overrides":{$overridesJson}}"""
    }

    /**
     * Minimal JSON-string escaping for the override-map keys. Keys come from
     * Spring's @ConfigurationProperties binding, which constrains them to
     * the [EmailTemplateRenderer.PurposeCategory.knownTemplates] set —
     * already validated to be canonical kebab-case template names by
     * [EmailEngineStartupValidator]. So in practice the keys are always
     * `[a-z0-9-]+` and this escape is defence-in-depth against a future
     * config-binding regression that lets unsafe characters through.
     */
    private fun escapeJsonString(input: String): String = buildString(input.length + 4) {
        for (ch in input) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    // Control characters — escape per RFC 8259 §7.
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
    }
}
