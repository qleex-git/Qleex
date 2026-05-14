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
 * PR-17 — pins the CTA-button contract across every template.
 *
 * The contract: every email with a CTA (an `mj-button` in MJML source)
 * MUST render as a clickable `<a>` tag with `href` pointing at the
 * resolved URL from the model (NOT the literal placeholder text used in
 * the build pipeline, NOT the `#` static-validator placeholder).
 *
 * Why this test class exists separately from EmailHtmlSnapshotTest:
 *
 * Pre-PR-17, every template's CTA compiled to a styled `<p>` with NO
 * `<a>` wrapper — `<mj-button th:href="...">` doesn't trigger MJML's
 * anchor generation because MJML doesn't recognise `th:href` as the
 * native `href` attribute. The snapshot test passed against the BROKEN
 * output (the goldens were captured from the buggy renderer), so the
 * snapshot regression check would never have caught the missing CTA.
 *
 * This test asserts the structural property directly: if the model
 * has a `ctaUrl`, the rendered HTML must contain `<a href="<that url>"`.
 * Belt-and-braces against future regressions to the build script's
 * post-process step or to MJML's button compilation.
 *
 * Coverage: all templates in [EmailPreviewFixtures.ALL_TEMPLATES] that
 * have a `ctaUrl` / `downloadUrl` / `fiscalReceiptUrl` / `loginUrl` in
 * their fixture model. Templates without a CTA (e.g. OTP-only) are
 * skipped.
 */
class EmailCtaButtonTest {

    private val renderer = buildRenderer()

    @TestFactory
    fun `every template's CTA renders as a clickable anchor with the resolved URL`(): List<DynamicTest> {
        return EmailPreviewFixtures.ALL_TEMPLATES.flatMap { template ->
            // PR-17 review-fix MED-2: use the explicit primary-CTA var
            // mapping rather than a fallback chain. The fallback chain
            // resolved payment-receipt to its secondary text-link `ctaUrl`
            // and missed the actual button (`fiscalReceiptUrl`), so the
            // test passed even if the fiscal-receipt button regressed.
            val ctaVar = EmailPreviewFixtures.primaryCtaVar(template)
                ?: return@flatMap emptyList<DynamicTest>()
            val model = EmailPreviewFixtures.seedModel(template, Locale.forLanguageTag("ru"), "CLIENT")
            val ctaUrl = model[ctaVar] as? String
            if (ctaUrl.isNullOrBlank()) {
                // primaryCtaVar said this template has a CTA but the fixture
                // doesn't populate the var. Fail loudly — this is a fixture
                // bug, not a "skip silently" case.
                return@flatMap listOf(
                    DynamicTest.dynamicTest("$template — fixture missing required '$ctaVar'") {
                        org.junit.jupiter.api.Assertions.fail<Unit>(
                            "$template — primaryCtaVar()=$ctaVar but fixture has no value; CTA test cannot run",
                        )
                    },
                )
            }
            listOf(
                DynamicTest.dynamicTest("$template — CTA URL appears in a clickable <a href> with rel=noopener") {
                    val rendered = renderer.render(
                        EmailTemplateRenderer.RenderInput(
                            template = template,
                            locale = Locale.forLanguageTag("ru"),
                            deliveryId = EmailPreviewFixtures.FIXED_DELIVERY_ID,
                            unsubscribeUrl = "https://qleex.com/email/unsubscribe?token=stub",
                            model = model,
                        ),
                    )

                    // Critical: no leftover build-pipeline placeholder text. If
                    // build-email-templates.js's THYMELEAF: post-process regex
                    // ever fails to match (e.g. someone adds a new model var
                    // without updating the regex), this surfaces immediately.
                    // The build script also hard-fails at compile time on this
                    // (PR-17 review-fix MED-1) — runtime check is defence in
                    // depth.
                    assertFalse(
                        rendered.htmlBody.contains("THYMELEAF:"),
                        "$template — leftover THYMELEAF: placeholder in rendered output, post-process regex didn't match",
                    )

                    // Critical: no leftover `#` static-validator placeholder
                    // as the live href value. Thymeleaf's th:href should have
                    // overridden the `href="#"` placeholder at render time.
                    assertFalse(
                        rendered.htmlBody.contains("href=\"#\""),
                        "$template — leftover href=\"#\" placeholder in rendered output, Thymeleaf th:href did not fire (CTA is non-clickable)",
                    )

                    // Functional: the resolved URL appears in an <a href> in
                    // the body. Note that Thymeleaf URL-encodes special chars
                    // (e.g. `&` → `&amp;`) and that's correct HTML — strip
                    // before the substring check.
                    val htmlEscapedUrl = ctaUrl.replace("&", "&amp;")
                    assertTrue(
                        rendered.htmlBody.contains("<a href=\"$htmlEscapedUrl\"") ||
                            rendered.htmlBody.contains("<a href='$htmlEscapedUrl'"),
                        "$template — CTA URL '$ctaUrl' (from model var '$ctaVar') did not appear inside an <a href> tag. " +
                            "The button likely rendered as a non-clickable <p> (mj-button th:href bug).",
                    )

                    // PR-17 review-fix HIGH: tabnabbing guard. target="_blank"
                    // without rel="noopener noreferrer" lets the destination
                    // page rewrite window.opener.location on email clients
                    // that don't strip target attributes (some Outlook
                    // versions, Apple Mail, ProtonMail). MJML doesn't add rel
                    // by default — every CTA must declare it. Pin the
                    // contract here so a future template author who forgets
                    // the rel attribute fails the test.
                    assertTrue(
                        rendered.htmlBody.contains("rel=\"noopener noreferrer\""),
                        "$template — CTA anchor missing rel=\"noopener noreferrer\". " +
                            "MJML doesn't add it by default — declare rel=\"noopener noreferrer\" on the <mj-button>.",
                    )
                },
            )
        }
    }

    private fun buildRenderer(): EmailTemplateRenderer {
        val htmlResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"; suffix = ".html"; templateMode = TemplateMode.HTML
            characterEncoding = "UTF-8"; isCacheable = false; order = 1
            resolvablePatterns = setOf("email/*")
        }
        val textResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"; suffix = ""; templateMode = TemplateMode.TEXT
            characterEncoding = "UTF-8"; isCacheable = false; order = 2
            resolvablePatterns = setOf("email/*.txt")
        }
        val messageSource = ResourceBundleMessageSource().apply {
            setBasenames("messages/email/email", "messages/email/legal")
            setDefaultEncoding("UTF-8"); setUseCodeAsDefaultMessage(false)
            setFallbackToSystemLocale(false)
        }
        val engine = SpringTemplateEngine().apply {
            addTemplateResolver(htmlResolver); addTemplateResolver(textResolver)
            setTemplateEngineMessageSource(messageSource)
        }
        return EmailTemplateRenderer(engine, messageSource)
    }
}
