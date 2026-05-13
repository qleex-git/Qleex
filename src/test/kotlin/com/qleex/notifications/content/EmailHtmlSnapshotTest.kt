package com.qleex.notifications.content

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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
 * Golden-file snapshot test for rendered email HTML. The acceptance gate for the email plan
 * (`~/.claude/plans/wobbly-popping-parasol.md` § "Acceptance gate before merge") says:
 *
 * > Snapshot directory reviewed by eye and committed.
 *
 * This test enforces that contract by diffing each rendered template against the committed
 * snapshot under `src/test/resources/email-snapshots/`. A change to any template, partial,
 * i18n bundle, or renderer behaviour shows up as a diff in the PR — visible by eye in
 * GitHub's PR review. The author either accepts the diff (and updates the snapshot in the
 * same commit) or fixes the regression that produced it.
 *
 * # Updating snapshots
 *
 * Set `SNAPSHOT_UPDATE=true` and rerun:
 *
 * ```bash
 * SNAPSHOT_UPDATE=true ./gradlew test --tests 'com.qleex.notifications.content.EmailHtmlSnapshotTest'
 * git diff src/test/resources/email-snapshots/    # review BEFORE staging
 * git add src/test/resources/email-snapshots/
 * ```
 *
 * # Determinism
 *
 * `EmailPreviewFixtures.seedModel` returns a fixed map per (template, locale, role). The
 * `deliveryId` and `unsubscribeUrl` are pinned constants. Message-ID is deterministic from
 * `deliveryId`. There is no `Clock.now()` baked into any template — render output depends
 * only on the inputs above, so the snapshot is byte-stable across runs / machines.
 *
 * # Scope
 *
 * Role = CLIENT only — the role parameter only affects model values (counterparty labels);
 * a separate role-parametrised header test (`OutgoingEmailHeadersTest`) pins the eight
 * compliance headers across CLIENT/MASTER/ADMIN. Adding MASTER+ADMIN snapshots would 3x
 * the file count without catching meaningfully different rendering paths.
 */
class EmailHtmlSnapshotTest {

    private val renderer = buildRenderer()
    private val snapshotDir = File("src/test/resources/email-snapshots")
    private val updateMode = System.getenv("SNAPSHOT_UPDATE") == "true"

    @TestFactory
    fun `rendered HTML matches committed snapshot`(): List<DynamicTest> {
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

                    val file = File(snapshotDir, "$template-$langTag.html")
                    val htmlBody = rendered.htmlBody

                    // Strict invariant: Spring's MessageSource returns `??{key}_{locale}??` for
                    // missing i18n keys (we set `useCodeAsDefaultMessage(false)` so the failure
                    // is visible rather than swallowed). If this pattern appears in the rendered
                    // body, a template references a key that isn't in either email.properties
                    // or email_{locale}.properties. Caught 2026-05-13: booking-confirmed.mjml
                    // used `bookingConfirmed.heading` / `bookingConfirmed.intro` which were
                    // never in any bundle, so users would have received emails with placeholder
                    // strings in place of body copy.
                    val placeholderRegex = Regex("""\?\?[\w.-]+_\w+\?\?""")
                    val placeholders = placeholderRegex.findAll(htmlBody).map { it.value }.toList()
                    assertTrue(
                        placeholders.isEmpty(),
                        "$template / $langTag: unresolved i18n placeholders in rendered HTML: $placeholders. Add the missing keys to messages/email/email{,_$langTag}.properties.",
                    )

                    if (updateMode) {
                        file.parentFile.mkdirs()
                        file.writeText(htmlBody)
                        return@dynamicTest
                    }

                    assertTrue(
                        file.exists(),
                        "Snapshot file missing: ${file.path}. Run with SNAPSHOT_UPDATE=true to generate.",
                    )
                    val expected = file.readText()
                    assertEquals(
                        expected,
                        htmlBody,
                        "$template / $langTag: rendered HTML drifted from snapshot. Review the change in your editor; if intentional, regenerate with SNAPSHOT_UPDATE=true and review the diff in the PR.",
                    )
                }
            }
        }
        return tests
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
}
