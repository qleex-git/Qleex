package com.qleex.notifications.content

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
 * WCAG-AA accessibility checks against rendered email HTML. Catches the most common
 * email-accessibility regressions before they ship:
 *
 *  - `<html lang="...">` set so screen readers pick the right pronunciation engine.
 *  - Every `<img>` carries an `alt` attribute. Decorative images use `alt=""`; informative
 *    images use a descriptive value. Missing `alt` reads as "image of <filename>" in most
 *    screen readers — a poor experience and a Gmail Promotions-tab penalty.
 *  - Heading order is monotonic: a render that skips from `<h1>` straight to `<h3>` breaks
 *    the document outline.
 *  - Every `<a>` has either visible text content or an `aria-label` — link-with-no-text
 *    confuses both screen readers and inbox preview generators.
 *
 * Why regex over jsoup: pulling jsoup just for these four checks isn't worth the dependency
 * weight — the patterns below are simple, narrowly-scoped, and the failure messages name
 * the offending tag verbatim so debugging is straightforward. If accessibility coverage
 * grows past the present scope (colour contrast, ARIA role validity, focus order in
 * interactive emails), revisit with jsoup or a real HTML-accessibility tool.
 *
 * Scope: same `template × locale × role=CLIENT` matrix as `EmailHtmlSnapshotTest` —
 * accessibility is a property of the markup, not of the role-specific model values.
 */
class EmailAccessibilityTest {

    private val renderer = buildRenderer()

    @TestFactory
    fun `rendered HTML passes accessibility smoke checks`(): List<DynamicTest> {
        val tests = mutableListOf<DynamicTest>()
        for (template in EmailPreviewFixtures.ALL_TEMPLATES) {
            for (langTag in listOf("ru", "en")) {
                tests += DynamicTest.dynamicTest("$template / $langTag") {
                    val locale = Locale.forLanguageTag(langTag)
                    val deliveryId = UUID.fromString("11111111-2222-3333-4444-555555555555")
                    val unsubscribeUrl = "https://qleex.com/api/v1/public/notifications/unsubscribe?token=test"
                    val model = EmailPreviewFixtures.seedModel(template, locale, role = "CLIENT")

                    val rendered = renderer.render(
                        EmailTemplateRenderer.RenderInput(
                            template = template,
                            locale = locale,
                            deliveryId = deliveryId,
                            unsubscribeUrl = unsubscribeUrl,
                            model = model,
                        ),
                    )
                    val html = rendered.htmlBody
                    val ctx = "$template / $langTag"

                    assertLangAttribute(html, ctx)
                    assertEveryImageHasAlt(html, ctx)
                    assertHeadingOrderMonotonic(html, ctx)
                    assertEveryLinkHasAccessibleName(html, ctx)
                }
            }
        }
        return tests
    }

    private fun assertLangAttribute(html: String, ctx: String) {
        // <html lang="ru"> or <html lang="en"> — Thymeleaf renders this from the
        // template's xml:lang attribute. Missing → screen readers default to system lang.
        assertTrue(
            LANG_REGEX.containsMatchIn(html),
            "$ctx: <html> tag missing `lang` attribute (WCAG 3.1.1)",
        )
    }

    private fun assertEveryImageHasAlt(html: String, ctx: String) {
        // Every <img ...> must carry an alt attribute (value can be empty for decorative).
        // The negative regex finds <img> tags whose attribute list does NOT contain `alt=`.
        IMG_REGEX.findAll(html).forEach { match ->
            val tag = match.value
            assertTrue(
                ALT_ATTR_REGEX.containsMatchIn(tag),
                "$ctx: <img> missing alt attribute (WCAG 1.1.1): $tag",
            )
        }
    }

    private fun assertHeadingOrderMonotonic(html: String, ctx: String) {
        // Extract sequence of heading levels in document order. Allowed transitions:
        //   - same level (h2 → h2)
        //   - one level deeper (h2 → h3)
        //   - any level shallower (h3 → h2 / h3 → h1)
        // Forbidden:
        //   - skipping levels (h1 → h3 without h2 between)
        val levels = HEADING_REGEX.findAll(html).map { it.groupValues[1].toInt() }.toList()
        if (levels.isEmpty()) return // some compact emails (otp-login) have no headings

        var prev = levels.first()
        for (lvl in levels.drop(1)) {
            assertTrue(
                lvl <= prev + 1,
                "$ctx: heading order skips a level (h$prev → h$lvl). Full sequence: $levels",
            )
            prev = lvl
        }
    }

    private fun assertEveryLinkHasAccessibleName(html: String, ctx: String) {
        // <a ...>text</a> — the inner text must be non-blank after stripping nested tags,
        // OR the opening <a> must carry aria-label="…" / aria-labelledby="…".
        A_TAG_REGEX.findAll(html).forEach { match ->
            val opening = match.groupValues[1]
            val inner = match.groupValues[2]
            val plainText = inner.replace(Regex("<[^>]+>"), "").trim()
            val hasAriaLabel = ARIA_LABEL_REGEX.containsMatchIn(opening)
            assertTrue(
                plainText.isNotEmpty() || hasAriaLabel,
                "$ctx: <a> with no visible text and no aria-label (WCAG 2.4.4): <a$opening>$inner</a>",
            )
        }
    }

    private fun buildRenderer(): EmailTemplateRenderer {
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

    companion object {
        private val LANG_REGEX = Regex("""<html[^>]*\blang\s*=\s*['"][a-zA-Z-]+['"]""", RegexOption.IGNORE_CASE)
        private val IMG_REGEX = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val ALT_ATTR_REGEX = Regex("""\balt\s*=\s*['"]""", RegexOption.IGNORE_CASE)
        private val HEADING_REGEX = Regex("""<h([1-6])\b""", RegexOption.IGNORE_CASE)
        // Captures the opening-tag attributes (group 1) and inner HTML (group 2).
        // [^>]*? makes the attribute match non-greedy; DOT_MATCHES_ALL lets the inner
        // content span newlines, which MJML output frequently does for <a> contents.
        private val A_TAG_REGEX = Regex("""<a\b([^>]*?)>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val ARIA_LABEL_REGEX = Regex("""\baria-(?:label|labelledby)\s*=\s*['"]""", RegexOption.IGNORE_CASE)
    }
}
