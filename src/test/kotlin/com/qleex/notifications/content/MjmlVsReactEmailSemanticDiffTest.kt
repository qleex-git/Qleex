package com.qleex.notifications.content

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Migration contract — verifies that the react-email-rendered output for each
 * template is semantically equivalent to the frozen MJML baseline (the
 * `email-snapshots/` golden files from `EmailHtmlSnapshotTest`).
 *
 * **Lifecycle**: this test exists only for the duration of ADR-0012's
 * Phase 0-3. The Phase 4 retirement commit DELETES this file alongside
 * the MJML directory. Until then it is merge-blocking for every PR that
 * adds a react-email-rendered template.
 *
 * # How it skips when react-email output isn't built yet
 *
 * Each (template × locale) dynamic test calls `Assumptions.assumeTrue(...)`
 * on the presence of the corresponding `classpath:/templates/email-rx/<name>.html`
 * file. Phase 0 ships the test scaffold with NO files in `email-rx/`, so
 * every dynamic test resolves as SKIPPED. As Phase 1+ waves land each
 * migrated template, the corresponding (template × locale) cell ACTIVATES
 * and starts asserting parity. There is no "all-or-nothing" gate —
 * incremental opt-in matches the per-template engine-override rollout.
 *
 * # What "semantic equivalence" means here
 *
 * `normalise(html)` (see below) strips:
 *  - Insignificant whitespace (text node trim + attribute-value collapse).
 *  - Attribute ordering (jsoup sorts alphabetically after the walk).
 *  - HTML-entity differences (`&#39;` vs `'`, etc.) via `text()` extraction.
 *  - Thymeleaf-bridge artefacts: `th:*` attributes (live in source HTML,
 *    consumed by the runtime engine) AND any leftover sentinel substrings
 *    of the form `__TH_*__` or `<!--TH:*-->` (these should never reach the
 *    runtime, but tolerating them here lets the test focus on rendering
 *    parity, not bridge-leak detection — that's the build-script's job).
 *
 * What we DO assert:
 *  - Same set of element tags (preserve email-client layout).
 *  - Same hierarchical structure (tables-within-tables for Outlook).
 *  - Same per-element attribute set (style, width, height, role).
 *  - Same text content (after entity decoding).
 *
 * If a future template produces a structurally-equivalent but
 * visually-different output (e.g., react-email's `<Button>` wraps the
 * label differently), the diff surfaces here and the wave author decides
 * whether to accept the diff (update snapshot via `EmailHtmlSnapshotTest`
 * SNAPSHOT_UPDATE=true workflow) or fix the component.
 *
 * # Why we don't reuse `EmailHtmlSnapshotTest`
 *
 * `EmailHtmlSnapshotTest` does BYTE-equal comparison against committed
 * golden files. After cutover its golden files become the react-email
 * output. This test does NORMALISED-equal comparison against the
 * **pre-migration MJML** baseline — the guardrail that the migration
 * isn't silently changing user-visible structure during the parallel-
 * pipeline window. After Phase 4 retirement, `EmailHtmlSnapshotTest`
 * remains as the steady-state contract; this test is removed.
 */
@Disabled(
    "ADR 0012 Phase 1.4 finding (commit 5f28e14 + review): cross-engine HTML " +
        "structural equivalence between MJML and react-email is unattainable " +
        "(XHTML 1.0 vs HTML5 doctypes, preview-div placement differs, table cell " +
        "hierarchies differ, kebab vs camelCase style strings). The original " +
        "premise of this test does not hold. Kept on disk during Phases 1-3 to " +
        "preserve institutional memory of the rejected design; deleted in Phase 4 " +
        "retirement alongside EmailHtmlSnapshotTest taking over as the byte-equal " +
        "golden-file contract. The real gate is ReactEmailPilotSmokeTest (engine-" +
        "agnostic structural checks) + the manual cross-client GATE in Phase 1.5.",
)
class MjmlVsReactEmailSemanticDiffTest {

    private val renderer = buildReactEmailRenderer()
    private val snapshotDir = File("src/test/resources/email-snapshots")

    companion object {
        /**
         * Templates whose react-email output is intentionally structurally
         * divergent from the MJML baseline and is awaiting Phase 1 GATE
         * manual review (ADR 0012 § Phase 1.5).
         *
         * Background: the semantic-diff test was originally designed assuming
         * react-email would produce a layout equivalent enough to MJML's that
         * jsoup-normalised DOM diff would assert parity. Empirical Phase 1.4
         * porting revealed this expectation is structurally unattainable:
         *  - react-email emits XHTML 1.0 Transitional; MJML emits HTML5
         *  - react-email's preview <div> lives between <head> and <body>;
         *    MJML's lives inside <body>
         *  - react-email's <Section> uses different table-cell hierarchies
         *    than MJML's `<mj-section>` compiled output
         *  - the in-render inline-style strings differ (kebab-case vs
         *    camelCase resolution paths)
         *
         * The truth-of-rendering is the manual cross-client GATE: a template
         * is "good" iff it renders correctly in Yandex Mail / Outlook 2019 /
         * Gmail / iOS Mail — NOT iff its serialised HTML matches MJML.
         *
         * Templates listed here SKIP this test with a clear message naming
         * the GATE phase. When Kirill's manual review accepts a template:
         *  - leave it in this set (cross-engine HTML divergence is
         *    permanent), OR
         *  - drop it from the set AND retire the test for that template
         *    via EmailHtmlSnapshotTest (which is the byte-equal golden
         *    file contract going forward).
         *
         * If a future migrated template is NOT in this set AND its rx file
         * exists, the test still runs and asserts parity — guarding against
         * accidental new templates that DO claim MJML-equivalence.
         */
        private val PHASE_1_GATE_PENDING: Set<String> = setOf(
            "otp-login",
            "booking-confirmed",
            "reminder-1h",
        )
    }

    @TestFactory
    fun `react-email render matches frozen MJML baseline (semantic DOM diff)`(): List<DynamicTest> {
        val tests = mutableListOf<DynamicTest>()
        for (template in EmailPreviewFixtures.ALL_TEMPLATES) {
            for (langTag in listOf("ru", "en")) {
                tests += DynamicTest.dynamicTest("$template / $langTag") {
                    // SKIP-not-FAIL: classpath check for the react-email-built HTML.
                    // Phase 0 ships zero files here; Phase 1+ adds them per wave.
                    val rxResource = javaClass.classLoader.getResource("templates/email-rx/$template.html")
                    assumeTrue(
                        rxResource != null,
                        "templates/email-rx/$template.html not yet built — Phase 1+ wave will activate this assertion.",
                    )

                    // SKIP-not-FAIL: templates awaiting Phase 1.5 GATE manual review
                    // are exempted from the DOM-equality assertion. See the
                    // PHASE_1_GATE_PENDING KDoc for the empirical rationale.
                    assumeTrue(
                        template !in PHASE_1_GATE_PENDING,
                        "$template / $langTag: Phase 1 GATE manual review pending per ADR 0012 § Phase 1.5. " +
                            "Cross-engine HTML structural divergence is expected; the truth-of-rendering " +
                            "is the manual cross-client check in Yandex Mail / Outlook 2019 / Gmail / iOS Mail.",
                    )

                    val baselineFile = File(snapshotDir, "$template-$langTag.html")
                    assumeTrue(
                        baselineFile.exists(),
                        "MJML baseline missing: ${baselineFile.path}",
                    )

                    val locale = Locale.forLanguageTag(langTag)
                    val deliveryId = UUID.fromString("11111111-2222-3333-4444-555555555555")
                    val unsubscribeUrl = "https://qleex.com/api/v1/public/notifications/unsubscribe?token=test"
                    val model = EmailPreviewFixtures.seedModel(template, locale, role = "CLIENT")

                    val rxRendered = renderer.render(
                        EmailTemplateRenderer.RenderInput(
                            template = template,
                            locale = locale,
                            deliveryId = deliveryId,
                            unsubscribeUrl = unsubscribeUrl,
                            model = model,
                        ),
                    ).htmlBody

                    val mjmlBaseline = baselineFile.readText()

                    assertEquals(
                        normalise(mjmlBaseline),
                        normalise(rxRendered),
                        "$template / $langTag: react-email output diverged semantically from frozen MJML baseline. " +
                            "Run with SNAPSHOT_UPDATE=true to refresh the EmailHtmlSnapshotTest golden " +
                            "if the divergence is intentional, then re-review THIS test's failure to " +
                            "decide whether the structural change is acceptable.",
                    )
                }
            }
        }
        return tests
    }

    /**
     * Normalise an HTML document for semantic comparison. Order matters:
     *   1. parse → jsoup canonicalises tag casing and quote styles
     *   2. strip Thymeleaf-bridge artefacts (`th:*` attrs, sentinel substrings)
     *   3. sort each element's attributes alphabetically
     *   4. trim text + collapse internal whitespace runs
     *   5. emit via outerHtml() with pretty-print off
     */
    private fun normalise(html: String): String {
        val doc = Jsoup.parse(html)
        doc.outputSettings()
            .prettyPrint(false)
            .indentAmount(0)
            .outline(false)
        stripBridgeArtefacts(doc)
        canonicaliseAttributes(doc)
        return doc.outerHtml()
            // Collapse consecutive whitespace inside text nodes; jsoup keeps them as-is.
            .replace(Regex("\\s+"), " ")
            .replace(Regex(">\\s+<"), "><")
            .trim()
    }

    private fun stripBridgeArtefacts(doc: Document) {
        doc.allElements.forEach { el ->
            // Remove every th:* attribute — they're source-side directives consumed by
            // the runtime engine, not part of the final HTML the recipient sees.
            val toRemove = el.attributes().asList()
                .map { it.key }
                .filter { it.startsWith("th:") }
            toRemove.forEach { el.removeAttr(it) }
        }
        // Sentinel substrings should never survive the build's post-process step;
        // strip here so a leak doesn't break this test's invariant (the build's
        // own grep step is the authoritative leak detector).
        val sentinelRegex = Regex("(__TH_[A-Z_]+(?:__[A-Za-z0-9._,]+)*?__TH_END__)|(<!--TH:[a-zA-Z]+(?::[A-Za-z0-9._,]+)*-->)")
        doc.allElements.forEach { el ->
            el.textNodes().forEach { tn ->
                tn.text(sentinelRegex.replace(tn.text(), ""))
            }
        }
    }

    private fun canonicaliseAttributes(doc: Document) {
        doc.allElements.forEach { el -> sortAttributes(el) }
    }

    private fun sortAttributes(el: Element) {
        val sorted = el.attributes().asList().sortedBy { it.key }
        // Re-add in sorted order; jsoup preserves insertion order in outerHtml.
        el.attributes().asList().forEach { el.removeAttr(it.key) }
        sorted.forEach { el.attr(it.key, it.value) }
    }

    /**
     * Render via the production-shape resolver but with `engineByTemplate` forcing
     * REACT_EMAIL for every template — that's how this test simulates a fully-migrated
     * world. The classpath `templates/email-rx/` lookup acts as the per-template
     * "ready / not ready" signal (`assumeTrue` above).
     */
    private fun buildReactEmailRenderer(): EmailTemplateRenderer {
        val htmlResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"
            suffix = ".html"
            templateMode = TemplateMode.HTML
            characterEncoding = "UTF-8"
            isCacheable = false
            order = 1
            // ADR 0012 — both prefixes for the parallel-pipelines window.
            resolvablePatterns = setOf("email/*", "email-rx/*")
        }
        val textResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"
            suffix = ""
            templateMode = TemplateMode.TEXT
            characterEncoding = "UTF-8"
            isCacheable = false
            order = 2
            // .txt companions live ONLY at templates/email/ (engine-independent —
            // see EmailTemplateRenderer.kt KDoc). The earlier `"email-rx/*.txt"`
            // pattern here was inert today AND misleading for future authors —
            // dropped per code-reviewer pass on commit 5f28e14.
            resolvablePatterns = setOf("email/*.txt")
        }
        val messageSource = ResourceBundleMessageSource().apply {
            setBasenames("messages/email/email", "messages/email/legal")
            setDefaultEncoding("UTF-8")
            setUseCodeAsDefaultMessage(false)
            setFallbackToSystemLocale(false)
        }
        val engine = SpringTemplateEngine().apply {
            addTemplateResolver(htmlResolver)
            addTemplateResolver(textResolver)
            setTemplateEngineMessageSource(messageSource)
        }
        // Force every template through REACT_EMAIL via a synthetic engine-by-template
        // map covering all known templates. The `assumeTrue` in each dynamic test
        // bypasses the assertion when the corresponding `email-rx/*.html` file isn't
        // present on the classpath — so a forced override doesn't cause spurious
        // TemplateInputException; the test simply skips.
        val props = EmailEngineProperties().apply {
            engineByTemplate = EmailPreviewFixtures.ALL_TEMPLATES.associateWith { EmailEngine.REACT_EMAIL }
        }
        val flag = EmailEngineFlag(props)
        return EmailTemplateRenderer(engine, messageSource, flag)
    }
}
