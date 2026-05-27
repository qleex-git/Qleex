package com.qleex.notifications.content

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.util.Locale
import java.util.UUID

/**
 * ADR 0012 Phase 1.4 smoke test — verifies that the 3 pilot react-email
 * templates (otp-login, booking-confirmed, reminder-1h) load through
 * Spring's Thymeleaf engine without exception AND that the resulting HTML
 * contains the substitution markers we expect: the 8 compliance headers,
 * the canonical brand classes (`qleex-bg`, `qleex-card`, `qleex-footer-bg`),
 * the i18n message values that should have been resolved at render time,
 * and zero residual sentinel residue.
 *
 * Companion to the manual cross-client GATE at
 * `docs/runbooks/email-rx-phase1-gate.md` (operator-driven inbox-render
 * checks in 7 mail clients). MjmlVsReactEmailSemanticDiffTest used to sit
 * alongside this file as an automated parity check, but was deleted in
 * Phase E1 (2026-05-27) — cross-engine DOM-equality between MJML and
 * react-email is structurally unattainable. This test asserts the WEAKER
 * claim that react-email's output is a valid renderable artefact through
 * our Spring pipeline — enough to send via the real EmailDeliveryService
 * once an operator flips `app.email.engine-by-template.<name>=react_email`.
 *
 * Retires alongside Phase 4 when MJML is deleted and the steady-state
 * snapshot test takes over.
 */
class ReactEmailPilotSmokeTest {

    // Init order: rxOutputDir must be declared BEFORE renderer because
    // buildReactEmailRenderer() reads it. Kotlin val initialization is
    // top-to-bottom.
    private val rxOutputDir = java.io.File("src/main/resources/templates/email-rx")
    private val renderer = buildReactEmailRenderer()

    /**
     * Dynamic discovery — list every template that has a react-email-built
     * `.html` output. Phase 3 waves add new templates by dropping `.tsx`
     * files into `email-src-rx/`; the build emits the corresponding `.html`
     * under `templates/email-rx/`; this test picks them up automatically
     * without per-wave maintenance.
     */
    private fun migratedRxTemplates(): List<String> =
        rxOutputDir.listFiles { f -> f.name.endsWith(".html") }
            ?.map { it.name.removeSuffix(".html") }
            ?.sorted()
            ?: emptyList()

    @TestFactory
    fun `all migrated rx templates load through Spring Thymeleaf and substitute correctly`(): List<DynamicTest> {
        val migrated = migratedRxTemplates()
        val tests = mutableListOf<DynamicTest>()
        for (template in migrated) {
            for (langTag in listOf("ru", "en")) {
                tests += DynamicTest.dynamicTest("$template / $langTag") {
                    val locale = Locale.forLanguageTag(langTag)
                    val deliveryId = UUID.fromString("11111111-2222-3333-4444-555555555555")
                    val unsubscribeUrl = "https://qleex.com/api/v1/public/notifications/unsubscribe?token=test"
                    val model = EmailPreviewFixtures.seedModel(template, locale, role = "CLIENT")

                    val result = renderer.render(
                        EmailTemplateRenderer.RenderInput(
                            template = template,
                            locale = locale,
                            deliveryId = deliveryId,
                            unsubscribeUrl = unsubscribeUrl,
                            model = model,
                        ),
                    )

                    // 8 compliance headers populated by the renderer (engine-independent).
                    val missing = EmailTemplateRenderer.REQUIRED_HEADERS - result.headers.keys
                    assertTrue(missing.isEmpty(), "$template / $langTag: missing headers $missing")

                    // Subject / preview populated by MessageSource.
                    assertFalse(result.subject.isBlank(), "$template / $langTag: subject blank")
                    assertFalse(result.previewText.isBlank(), "$template / $langTag: preview blank")

                    // No bridge-sentinel residue (would mean a runtime substitution failed
                    // OR the bridge emitted something the post-process missed).
                    val sentinels = listOf("__TH_", "<!--TH:", "THYMELEAF:", "data-th-")
                    val leaks = sentinels.filter { result.htmlBody.contains(it) }
                    assertTrue(
                        leaks.isEmpty(),
                        "$template / $langTag: sentinel residue in HTML body: $leaks",
                    )

                    // Brand classes survive through the engine — dark-mode CSS targets them.
                    listOf("qleex-bg", "qleex-card", "qleex-footer-bg").forEach { cls ->
                        assertTrue(
                            result.htmlBody.contains(cls),
                            "$template / $langTag: brand class .$cls missing — dark-mode CSS won't apply",
                        )
                    }

                    // Layout supplies the dark-mode @media block. It must survive react-
                    // email's render (we drop juice on the rx branch precisely to keep it).
                    assertTrue(
                        result.htmlBody.contains("prefers-color-scheme: dark"),
                        "$template / $langTag: dark-mode @media block missing",
                    )

                    // Plain-text companion still loads from templates/email/<name>.txt
                    // (engine-independent — Phase 4 retirement migrates them).
                    assertFalse(result.plainBody.isBlank(), "$template / $langTag: plain text blank")
                }
            }
        }
        return tests
    }

    /**
     * Forces `REACT_EMAIL` for the pilot templates via engineByTemplate, leaving
     * the global default at `MJML`. Mirrors what a Phase 1.5 GATE operator
     * would set in `application-staging.yml` to A/B render a single template.
     */
    private fun buildReactEmailRenderer(): EmailTemplateRenderer {
        val htmlResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"
            suffix = ".html"
            templateMode = TemplateMode.HTML
            characterEncoding = "UTF-8"
            isCacheable = false
            order = 1
            resolvablePatterns = setOf("email/*", "email-rx/*")
        }
        val textResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"
            suffix = ""
            templateMode = TemplateMode.TEXT
            characterEncoding = "UTF-8"
            isCacheable = false
            order = 2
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
        // Force REACT_EMAIL for every migrated template (dynamically discovered
        // from the filesystem) — eliminates per-wave maintenance.
        val migrated = rxOutputDir.listFiles { f -> f.name.endsWith(".html") }
            ?.map { it.name.removeSuffix(".html") }
            ?: emptyList()
        val props = EmailEngineProperties().apply {
            engineByTemplate = migrated.associateWith { EmailEngine.REACT_EMAIL }
        }
        val flag = EmailEngineFlag(props)
        return EmailTemplateRenderer(engine, messageSource, flag)
    }
}
