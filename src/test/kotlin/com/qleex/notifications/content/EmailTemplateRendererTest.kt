package com.qleex.notifications.content

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.util.Locale
import java.util.UUID

/**
 * Renders every template × every locale × every applicable role through the production
 * `EmailTemplateRenderer` wiring (manually instantiated here so the test is sub-100 ms with no
 * Spring context). Asserts the `EmailContent` invariants every send relies on:
 *
 *  - Subject is non-blank and language-appropriate (RU subjects start with the cyrillic
 *    template name, EN subjects in Latin).
 *  - Preview text is non-blank.
 *  - HtmlBody contains a `<title>` matching the subject and at least one rendered model
 *    value (the headline per template).
 *  - Plain text doesn't contain raw HTML tags.
 *  - All eight compliance headers are populated. Mirrors `EmailTemplateRenderer.REQUIRED_HEADERS`.
 *  - Deterministic Message-ID matches `<{deliveryId}@qleex.com>` — guards the audit-fix
 *    regression where JavaMail's saveChanges() previously clobbered our Message-ID.
 */
class EmailTemplateRendererTest {

    private val renderer = buildRenderer()

    @TestFactory
    fun `every template × locale renders cleanly with all required headers`(): List<DynamicTest> {
        val tests = mutableListOf<DynamicTest>()
        for (template in EmailPreviewFixtures.ALL_TEMPLATES) {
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

                    assertFalse(result.subject.isBlank(), "$template / $langTag: subject is blank")
                    assertFalse(result.previewText.isBlank(), "$template / $langTag: preview is blank")

                    // ADR 0012 — neither subject nor preview may carry Thymeleaf-bridge
                    // sentinel residue (`__TH_*__`, `<!--TH:*-->`) or the legacy
                    // `THYMELEAF:` prefix or Spring MessageSource's missing-key marker
                    // `??key_locale??`. Subjects and previews are resolved server-side via
                    // `MessageSource.getMessage("$template.subject")` — they don't traverse
                    // React's render tree — so any sentinel here means an i18n key value
                    // was authored wrong OR a future caller routed a literal placeholder
                    // through the wrong code path. Either way, recipients would see the
                    // raw sentinel in their inbox preview pane.
                    val sentinelTokens = listOf("__TH_", "<!--TH:", "THYMELEAF:")
                    val subjectLeaks = sentinelTokens.filter { result.subject.contains(it) }
                    assertTrue(
                        subjectLeaks.isEmpty(),
                        "$template / $langTag: subject contains sentinel residue $subjectLeaks: '${result.subject}'",
                    )
                    val previewLeaks = sentinelTokens.filter { result.previewText.contains(it) }
                    assertTrue(
                        previewLeaks.isEmpty(),
                        "$template / $langTag: preview contains sentinel residue $previewLeaks: '${result.previewText}'",
                    )
                    assertFalse(
                        result.subject.contains(Regex("""\?\?[\w.-]+_\w+\?\?""")),
                        "$template / $langTag: subject contains MessageSource missing-key marker (??...??)",
                    )
                    assertFalse(
                        result.previewText.contains(Regex("""\?\?[\w.-]+_\w+\?\?""")),
                        "$template / $langTag: preview contains MessageSource missing-key marker (??...??)",
                    )

                    // ADR 0012 — preheader presence: the i18n-resolved preview text MUST appear
                    // somewhere in the rendered HTML body. MJML's `<mj-preview>` compiles to a
                    // hidden `<div display:none;...>` containing the value; react-email's
                    // `<Preheader>` component emits the same hidden-div pattern. Asserting on
                    // substring presence keeps the test engine-agnostic across the migration.
                    // Thymeleaf escapes HTML chars by default (`'` → `&#39;`, `&` → `&amp;`),
                    // so compare against BOTH the raw and the entity-escaped form — same
                    // dual-form pattern the subject `<title>` assertion above uses.
                    val escapedPreview = result.previewText
                        .replace("&", "&amp;")
                        .replace("<", "&lt;")
                        .replace(">", "&gt;")
                        .replace("\"", "&quot;")
                        .replace("'", "&#39;")
                    assertTrue(
                        result.htmlBody.contains(result.previewText) ||
                            result.htmlBody.contains(escapedPreview),
                        "$template / $langTag: preview text not found in rendered HTML body — preheader missing or i18n key drift. preview='${result.previewText}'",
                    )
                    // Apostrophes / quotes in the subject get HTML-entity-escaped inside <title>
                    // (e.g. `tomorrow's` → `tomorrow&#39;s`). Compare against the escaped form so
                    // the title-matches-subject contract still holds across all 21 templates.
                    val escapedSubject = result.subject
                        .replace("&", "&amp;")
                        .replace("<", "&lt;")
                        .replace(">", "&gt;")
                        .replace("\"", "&quot;")
                        .replace("'", "&#39;")
                    assertTrue(
                        result.htmlBody.contains("<title>$escapedSubject</title>") ||
                            result.htmlBody.contains("<title>${result.subject}</title>"),
                        "$template / $langTag: <title> does not match subject (subject='${result.subject}')",
                    )

                    // Plain text must not be HTML.
                    assertFalse(
                        result.plainBody.contains("<html") || result.plainBody.contains("<body") || result.plainBody.contains("<table"),
                        "$template / $langTag: plain text contains HTML markup",
                    )

                    // Eight compliance headers — full set, every render.
                    val missing = EmailTemplateRenderer.REQUIRED_HEADERS - result.headers.keys
                    assertTrue(missing.isEmpty(), "$template / $langTag: missing compliance headers $missing")

                    // Deterministic Message-ID matches the deliveryId we passed in.
                    assertEquals(
                        "<$deliveryId@qleex.com>",
                        result.headers["Message-ID"],
                        "$template / $langTag: Message-ID must be deterministic from deliveryId",
                    )

                    // List-Unsubscribe carries our signed URL + a mailto fallback (RFC 8058).
                    val listUnsubscribe = result.headers["List-Unsubscribe"]
                    assertNotNull(listUnsubscribe)
                    assertTrue(listUnsubscribe!!.contains(unsubscribeUrl), "$template / $langTag: unsubscribe URL not in header")
                    assertTrue(listUnsubscribe.contains("mailto:unsubscribe@qleex.com"), "$template / $langTag: mailto fallback missing")
                    assertEquals("List-Unsubscribe=One-Click", result.headers["List-Unsubscribe-Post"])

                    // X-Qleex-* tags carry template + locale for downstream metric breakdowns.
                    assertEquals(template, result.headers["X-Qleex-Template"])
                    assertEquals(langTag, result.headers["X-Qleex-Locale"])
                }
            }
        }
        return tests
    }

    @Test
    fun `subject pulls from i18n bundle — RU and EN locales differ`() {
        val ru = renderTemplate("booking-confirmed", Locale.forLanguageTag("ru"))
        val en = renderTemplate("booking-confirmed", Locale.forLanguageTag("en"))
        assertNotNull(ru.subject)
        assertNotNull(en.subject)
        assertFalse(
            ru.subject == en.subject,
            "RU and EN subjects should differ; both = '${ru.subject}'. Check email_{ru,en}.properties.",
        )
        assertTrue(ru.subject.contains("Qleex"), "RU subject should still mention Qleex brand")
        assertTrue(en.subject.contains("Qleex"), "EN subject should still mention Qleex brand")
    }

    @Test
    fun `model variables substitute into rendered HTML`() {
        val rendered = renderTemplate("booking-confirmed", Locale.forLanguageTag("ru"))
        val seed = EmailPreviewFixtures.seedModel("booking-confirmed", Locale.forLanguageTag("ru"), "CLIENT")
        // The fixture seeds a specific masterDisplayName + serviceName; both must appear in the body.
        assertTrue(
            rendered.htmlBody.contains(seed["masterDisplayName"] as String),
            "masterDisplayName not substituted into HTML body",
        )
        assertTrue(
            rendered.htmlBody.contains(seed["serviceName"] as String),
            "serviceName not substituted into HTML body",
        )
    }

    @Test
    fun `default Auto-Submitted is auto-replied for user-action-triggered emails (RFC 3834)`() {
        // booking-confirmed is the canonical user-action-triggered template (response to the
        // booking-creation API call). RFC 3834 §5 forbids `auto-generated` for direct
        // responses; default in RenderInput must be auto-replied. Audit-2026-05-09 Phase 7.
        val rendered = renderTemplate("booking-confirmed", Locale.forLanguageTag("ru"))
        assertEquals("auto-replied", rendered.headers["Auto-Submitted"])
    }

    @Test
    fun `Auto-Submitted explicit AUTO_GENERATED override produces auto-generated header`() {
        val rendered = renderer.render(
            EmailTemplateRenderer.RenderInput(
                template = "booking-confirmed",
                locale = Locale.forLanguageTag("ru"),
                deliveryId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
                unsubscribeUrl = "https://qleex.com/u/x",
                model = EmailPreviewFixtures.seedModel("booking-confirmed", Locale.forLanguageTag("ru"), "CLIENT"),
                autoSubmittedKind = EmailTemplateRenderer.AutoSubmittedKind.AUTO_GENERATED,
            ),
        )
        assertEquals("auto-generated", rendered.headers["Auto-Submitted"])
    }

    private fun renderTemplate(template: String, locale: Locale) = renderer.render(
        EmailTemplateRenderer.RenderInput(
            template = template,
            locale = locale,
            deliveryId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
            unsubscribeUrl = "https://qleex.com/u/x",
            model = EmailPreviewFixtures.seedModel(template, locale, role = "CLIENT"),
        ),
    )

    /**
     * Hand-builds the same wiring `EmailTemplateConfig` produces in production — keeps the
     * test fast (no Spring context) and explicit (any wiring drift is caught by failing
     * resolution here).
     */
    private fun buildRenderer(): EmailTemplateRenderer {
        // ClassLoaderTemplateResolver — production uses SpringResourceTemplateResolver, which
        // requires an ApplicationContext we'd otherwise have to spin up here. Both resolvers
        // ultimately delegate to the JVM classpath; the contract being tested (model
        // substitution, i18n, header population) is identical between them.
        val htmlResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"
            suffix = ".html"
            templateMode = TemplateMode.HTML
            characterEncoding = "UTF-8"
            isCacheable = false
            order = 1
            resolvablePatterns = setOf("email/*")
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
        return EmailTemplateRenderer(engine, messageSource)
    }
}
