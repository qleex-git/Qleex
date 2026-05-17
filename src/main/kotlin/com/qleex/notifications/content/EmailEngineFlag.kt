package com.qleex.notifications.content

import jakarta.annotation.PostConstruct
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component

/**
 * Template engine selector for the §react-email migration (ADR 0012).
 *
 * **`MJML`** — read `classpath:/templates/email/<template>.html` (current).
 *
 * **`REACT_EMAIL`** — read `classpath:/templates/email-rx/<template>.html`
 * (build-time-rendered via `scripts/build-email-templates.js` from `.tsx`
 * sources in `src/main/resources/email-src-rx/`).
 *
 * During Phase 0-3 both engines coexist on disk; this enum + the surrounding
 * properties decide which Spring's Thymeleaf engine reads. Phase 4 retires
 * MJML — only `REACT_EMAIL` remains, the enum is removed entirely.
 *
 * NOT a `DomainEventType` — engine flips are audit-only, never outbox-routed.
 * See ADR 0012 §"Audit-event additions" for the rationale.
 */
enum class EmailEngine {
    MJML,
    REACT_EMAIL,
}

/**
 * Runtime configuration for the template-engine flag.
 *
 *  - [engine] — the **default** engine for any template not in [engineByTemplate].
 *    During Phases 0-3 stays `MJML`; the Phase 3 cutover commit flips to
 *    `REACT_EMAIL` in `application-prod.yml`.
 *  - [engineByTemplate] — surgical per-template override map. Lets a single
 *    template flip back to `MJML` via config reload without redeploying
 *    code, AND lets Phase 3 waves opt individual templates IN to `REACT_EMAIL`
 *    while the default is still `MJML`. Keys must be canonical template names
 *    (kebab-case, matching `PurposeCategory.knownTemplates()`).
 *
 * Bean discovery: registered via `@ConfigurationPropertiesScan` on `Application.kt`
 * (same pattern as `EmailFeatureFlag`). The `@Component` annotation is
 * intentionally absent — adding it makes Spring Boot 3.x pick the component-
 * bean route and skip `@ConfigurationProperties` binding entirely, silently
 * leaving the map empty.
 */
@ConfigurationProperties(prefix = "app.email")
class EmailEngineProperties {
    var engine: EmailEngine = EmailEngine.MJML
    var engineByTemplate: Map<String, EmailEngine> = emptyMap()
}

/**
 * Read-only resolver over [EmailEngineProperties]. Single source of truth
 * for "which engine should render template X right now?". Mirrors the
 * `PaymentsFeatureFlag.require()` shape so the gate has one searchable name.
 *
 * Companion holds the **audit-action constants** used by future Phase 3
 * cutover code when emitting `EMAIL_ENGINE_FLIPPED` /
 * `EMAIL_TEMPLATE_OVERRIDE_CHANGED` via `AuditService.log(...)`. Audit-only
 * actions are inline string literals per the repo's pattern
 * (see ADR 0012 §"Audit-event additions"). Constants here just give them a
 * searchable home.
 */
@Component
class EmailEngineFlag(private val props: EmailEngineProperties) {
    /** Resolve the engine for a given template — per-template override wins. */
    fun resolve(template: String): EmailEngine =
        props.engineByTemplate[template] ?: props.engine

    /** The global default engine, ignoring per-template overrides. */
    val defaultEngine: EmailEngine get() = props.engine

    /**
     * All engine values currently in play across the default + override map.
     * Used by [EmailEngineStartupValidator] to decide which template
     * directories must exist at boot.
     */
    fun activeEngines(): Set<EmailEngine> =
        (props.engineByTemplate.values + props.engine).toSet()

    /** The override map (immutable view). */
    val overrides: Map<String, EmailEngine> get() = props.engineByTemplate

    companion object {
        const val ACTION_ENGINE_FLIPPED: String = "EMAIL_ENGINE_FLIPPED"
        const val ACTION_TEMPLATE_OVERRIDE_CHANGED: String = "EMAIL_TEMPLATE_OVERRIDE_CHANGED"
    }
}

/**
 * Boot-time validator: fail fast on configuration footguns that would
 * otherwise produce silent runtime failures.
 *
 * Two checks:
 *
 *  1. **Unknown template names** in `app.email.engine-by-template.<name>`.
 *     A typo would silently default to the global engine (no real harm, but
 *     the operator's intent is lost without any signal).
 *
 *  2. **`REACT_EMAIL` activated before its classpath subtree exists**. If an
 *     operator sets `EMAIL_ENGINE=react_email` (or an override to
 *     `REACT_EMAIL`) BEFORE Phase 1 ships react-email output to
 *     `templates/email-rx/`, every send through `EmailTemplateRenderer.render()`
 *     throws `TemplateInputException` with no boot-time signal. This was
 *     called out by a code-reviewer pass on commit 1a3c4d3 — see ADR 0012.
 *     The check looks up the classpath marker; the directory exists iff
 *     compileEmailTemplates has materialised a react-email build.
 *
 * Lives in the same package so `PurposeCategory.knownTemplates()` (internal
 * visibility) is accessible.
 */
@Component
class EmailEngineStartupValidator(private val flag: EmailEngineFlag, private val props: EmailEngineProperties) {
    @PostConstruct
    fun validate() {
        val known = EmailTemplateRenderer.PurposeCategory.knownTemplates()
        val unknown = props.engineByTemplate.keys - known
        check(unknown.isEmpty()) {
            "app.email.engine-by-template has unknown template names: $unknown. " +
                "Allowed values: see EmailTemplateRenderer.PurposeCategory TEMPLATE_CATEGORIES " +
                "(or PurposeCategory.knownTemplates() in code). Fix the override map or " +
                "add the template to TEMPLATE_CATEGORIES + EmailPreviewFixtures."
        }

        if (EmailEngine.REACT_EMAIL in flag.activeEngines()) {
            // Classpath lookup: a trailing slash signals "directory". Returns null when
            // the path is absent on the classpath. The fail-fast message names the env
            // var operators most likely flipped, so the fix is obvious without grepping.
            val marker = this::class.java.classLoader.getResource("templates/email-rx/")
            check(marker != null) {
                "app.email.engine=${flag.defaultEngine} (or engine-by-template override) " +
                    "references REACT_EMAIL but classpath:/templates/email-rx/ does NOT " +
                    "exist. Phase 1 of the ADR-0012 migration ships react-email build " +
                    "output to that directory; activating the engine before Phase 1 " +
                    "lands would throw TemplateInputException on every send. " +
                    "Revert EMAIL_ENGINE to mjml (or remove the override) until Phase 1 ships."
            }
        }
    }
}
