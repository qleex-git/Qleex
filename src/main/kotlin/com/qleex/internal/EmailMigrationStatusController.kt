package com.qleex.internal

import com.qleex.notifications.content.EmailEngine
import com.qleex.notifications.content.EmailEngineFlag
import com.qleex.notifications.content.EmailPreviewFixtures
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tags
import jakarta.annotation.PostConstruct
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Read-only inspection endpoint for the ADR-0012 react-email migration's
 * engine-flag state. Backs the `email-migration-soak-status` Grafana panel
 * AND is callable from CI / shell for the Phase 4 retirement gate (the PR
 * description must paste a green snapshot from this endpoint covering the
 * 14-day soak window).
 *
 * The Phase 4 retirement requires four conditions for 14 consecutive days
 * (see `docs/plans/react-email-migration.md` § Phase 4):
 *
 *  1. **Default engine = REACT_EMAIL AND no per-template MJML overrides** —
 *     enforceable from the flag state alone. Reported here as
 *     `phase4ReadinessFromFlag`.
 *  2. **Zero `email.render.error` over the 14-day window** — Prometheus
 *     query, NOT computed here. Grafana panel evaluates it.
 *  3. **Per-template bounce-rate delta ≤ +1pp vs pre-migration baseline** —
 *     Prometheus query, NOT computed here.
 *  4. **Zero `email-render-regression` GitHub issues open** — manual /
 *     GitHub-API check, NOT computed here.
 *
 * This endpoint is intentionally narrow: it reports what the JVM can
 * authoritatively know (flag state + template breakdown). The other three
 * conditions live in Grafana / Prometheus / GitHub. The Phase 4 panel
 * combines all four sources.
 *
 * Security: STAFF-only — same gate as `EmailPreviewController`. Flag state
 * is not a secret but isn't useful to non-operators either.
 *
 * Lifecycle: this controller is deleted by the same Phase 4 retirement
 * commit that drops `EmailEngineFlag` itself.
 */
@RestController
@RequestMapping("/api/v1/admin/email-migration-status")
class EmailMigrationStatusController(
    private val engineFlag: EmailEngineFlag,
) {
    @GetMapping
    @PreAuthorize("hasAuthority('STAFF')")
    fun status(): ResponseEntity<EmailMigrationStatusDto> {
        val allTemplates = EmailPreviewFixtures.ALL_TEMPLATES
        val perTemplate = allTemplates.associateWith { engineFlag.resolve(it) }
        val onMjml = perTemplate.values.count { it == EmailEngine.MJML }
        val onReactEmail = perTemplate.values.count { it == EmailEngine.REACT_EMAIL }
        val defaultEngine = engineFlag.defaultEngine
        val overrides = engineFlag.overrides

        val phase4Blockers = buildList {
            if (defaultEngine != EmailEngine.REACT_EMAIL) {
                add("default engine is $defaultEngine — Phase 4 requires REACT_EMAIL")
            }
            // Forward-compat: any override NOT pointing at REACT_EMAIL blocks Phase 4.
            // Today this matches "MJML overrides" 1:1, but if a future engine
            // (e.g., HANDLEBARS, A/B-test variant) is added, overrides to it would
            // ALSO block retirement of MJML — which is the correct semantic since
            // Phase 4's contract is "all 34 templates resolve to REACT_EMAIL".
            val nonReactOverrides = overrides.filterValues { it != EmailEngine.REACT_EMAIL }.keys
            if (nonReactOverrides.isNotEmpty()) {
                add(
                    "${nonReactOverrides.size} template(s) held off REACT_EMAIL via override: " +
                        nonReactOverrides.sorted().joinToString(", "),
                )
            }
        }

        return ResponseEntity.ok(
            EmailMigrationStatusDto(
                defaultEngine = defaultEngine.name,
                engineByTemplate = overrides.mapValues { it.value.name },
                templatesTotal = allTemplates.size,
                templatesOnMjml = onMjml,
                templatesOnReactEmail = onReactEmail,
                phase4ReadinessFromFlag = phase4Blockers.isEmpty(),
                phase4Blockers = phase4Blockers,
                migrationDoc = "docs/plans/react-email-migration.md",
                adr = "docs/adr/0012-react-email-migration.md",
            ),
        )
    }
}

/**
 * Stable JSON shape for the migration-status endpoint. Grafana / scripts
 * pin against these field names; renames are breaking. The two `phase4*`
 * fields are the flag-only half of the four-condition Phase 4 gate (see
 * controller KDoc).
 */
data class EmailMigrationStatusDto(
    val defaultEngine: String,
    val engineByTemplate: Map<String, String>,
    val templatesTotal: Int,
    val templatesOnMjml: Int,
    val templatesOnReactEmail: Int,
    val phase4ReadinessFromFlag: Boolean,
    val phase4Blockers: List<String>,
    val migrationDoc: String,
    val adr: String,
)

/**
 * Prometheus-scrapable gauges mirroring the endpoint's flag-state fields.
 * Grafana's `email-migration.json` dashboard queries against these.
 *
 *  - `email_migration_templates_on_engine{engine}` — count of templates
 *    currently resolving via each engine. The two series sum to
 *    `EmailPreviewFixtures.ALL_TEMPLATES.size` (34).
 *  - `email_migration_phase4_ready` — 1.0 when flag-state alone clears the
 *    Phase 4 gate (default engine = REACT_EMAIL AND no MJML overrides),
 *    0.0 otherwise. Combined with the three Prometheus / GitHub conditions
 *    in the dashboard.
 *
 * Gauges read the flag at scrape time (lambda-backed `meterRegistry.gauge`),
 * so a config-reload that changes the engine is reflected within one scrape
 * interval without any push step.
 */
@Component
class EmailMigrationStatusGauges(
    private val engineFlag: EmailEngineFlag,
    private val meterRegistry: MeterRegistry,
) {
    @PostConstruct
    fun register() {
        EmailEngine.entries.forEach { engine ->
            meterRegistry.gauge(
                "email.migration.templates.on.engine",
                Tags.of("engine", engine.name),
                this,
            ) { _ ->
                EmailPreviewFixtures.ALL_TEMPLATES.count { engineFlag.resolve(it) == engine }.toDouble()
            }
        }
        meterRegistry.gauge(
            "email.migration.phase4.ready",
            this,
        ) { _ ->
            val defaultOk = engineFlag.defaultEngine == EmailEngine.REACT_EMAIL
            // Forward-compat: ANY override not pointing at REACT_EMAIL blocks
            // retirement (not just MJML ones). Mirrors the controller's
            // phase4Blockers logic — keep these in sync.
            val noNonReactOverride = engineFlag.overrides.values.none { it != EmailEngine.REACT_EMAIL }
            if (defaultOk && noNonReactOverride) 1.0 else 0.0
        }
    }
}
