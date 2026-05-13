package com.qleex.notifications.content

import com.qleex.notifications.transport.ConfigurationSet
import com.qleex.notifications.transport.OutgoingEmail
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
 * Pins invariant 3 of `~/.claude/plans/wobbly-popping-parasol.md`:
 *
 * > Compliance headers are present on every outbound message.
 *
 * The renderer's `requireCompleteHeaders()` runtime guard fails fast if a render returns
 * an `EmailContent` missing any of `EmailTemplateRenderer.REQUIRED_HEADERS`. This test
 * pins the contract across the full **(template × locale × role)** matrix so a future
 * template addition or i18n bundle edit that drops a header value is caught at CI time
 * rather than at the first prod send (where Gmail / Yahoo / Outlook now permanently 5xx
 * bulk mail without List-Unsubscribe).
 *
 * Why a separate file from `EmailTemplateRendererTest` — the renderer test already covers
 * `role=CLIENT` × every template × {ru, en}. This test extends to `role=MASTER` and
 * `role=ADMIN` so role-specific seed paths in `EmailPreviewFixtures` (counterparty labels,
 * gender, salutation) can't silently break a header path. Different file makes the
 * coverage intent grep-able (`OutgoingEmailHeadersTest`) and matches the plan's expected
 * test name.
 *
 * Coverage matrix as of 2026-05-13:
 *   21 templates × 2 locales × 3 roles = 126 dynamic tests, full sweep < 2 s on M2.
 */
class OutgoingEmailHeadersTest {

    private val renderer = buildRenderer()
    private val roles = listOf("CLIENT", "MASTER", "ADMIN")

    @TestFactory
    fun `every template × locale × role produces all eight required headers`(): List<DynamicTest> {
        val tests = mutableListOf<DynamicTest>()
        for (template in EmailPreviewFixtures.ALL_TEMPLATES) {
            for (langTag in listOf("ru", "en")) {
                for (role in roles) {
                    tests += DynamicTest.dynamicTest("$template / $langTag / $role") {
                        val locale = Locale.forLanguageTag(langTag)
                        val deliveryId = UUID.fromString("11111111-2222-3333-4444-555555555555")
                        val unsubscribeUrl = "https://qleex.com/api/v1/public/notifications/unsubscribe?token=test"
                        val model = EmailPreviewFixtures.seedModel(template, locale, role = role)

                        val result = renderer.render(
                            EmailTemplateRenderer.RenderInput(
                                template = template,
                                locale = locale,
                                deliveryId = deliveryId,
                                unsubscribeUrl = unsubscribeUrl,
                                model = model,
                            ),
                        )

                        // The set-difference is the assertion's diagnostic — fail message names
                        // the missing keys directly so a regression is one-glance debuggable.
                        val missing = EmailTemplateRenderer.REQUIRED_HEADERS - result.headers.keys
                        assertTrue(
                            missing.isEmpty(),
                            "$template / $langTag / $role: missing compliance headers $missing — see EmailTemplateRenderer.REQUIRED_HEADERS",
                        )

                        // Deterministic Message-ID, no JavaMail clobber, regardless of role.
                        assertEquals(
                            "<$deliveryId@qleex.com>",
                            result.headers["Message-ID"],
                            "$template / $langTag / $role: Message-ID not deterministic from deliveryId",
                        )

                        // RFC 8058 — every render must carry both halves of one-click
                        // unsubscribe so Gmail / Yandex Mail render the inbox-level button.
                        val listUnsubscribe = result.headers["List-Unsubscribe"]
                        assertNotNull(listUnsubscribe, "$template / $langTag / $role: List-Unsubscribe absent")
                        assertTrue(
                            listUnsubscribe!!.contains(unsubscribeUrl),
                            "$template / $langTag / $role: signed unsubscribe URL missing from header",
                        )
                        assertEquals(
                            "List-Unsubscribe=One-Click",
                            result.headers["List-Unsubscribe-Post"],
                            "$template / $langTag / $role: One-Click POST directive missing",
                        )

                        // X-Qleex-* tags carry the per-message routing context that the
                        // metric / log pipeline relies on. Drift here breaks dashboards.
                        assertEquals(template, result.headers["X-Qleex-Template"])
                        assertEquals(langTag, result.headers["X-Qleex-Locale"])

                        // The auto-suppression cluster (no NDR loop with rate-limited reply
                        // systems) — values are constants in the renderer, but assert them so
                        // a "let's make Auto-Submitted dynamic" refactor lands here first.
                        assertEquals("auto-replied", result.headers["Auto-Submitted"])
                        assertEquals("All", result.headers["X-Auto-Response-Suppress"])
                        assertEquals("bulk", result.headers["Precedence"])

                        // Build the OutgoingEmail wrapper that providers consume and call its
                        // runtime guard — this is the end-to-end pin for invariant 3 (every
                        // OutgoingEmail handed to `EmailProvider.send` must carry all eight
                        // headers; the guard throws IllegalStateException otherwise).
                        val outgoing = OutgoingEmail(
                            deliveryId = deliveryId,
                            to = "recipient@example.com",
                            from = "Qleex <noreply@qleex.com>",
                            replyTo = "support@qleex.com",
                            subject = result.subject,
                            htmlBody = result.htmlBody,
                            plainBody = result.plainBody,
                            headers = result.headers,
                            tags = mapOf("template" to template, "locale" to langTag),
                            configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
                        )
                        outgoing.requireCompleteHeaders()
                    }
                }
            }
        }
        return tests
    }

    private fun buildRenderer(): EmailTemplateRenderer {
        // Mirrors EmailTemplateRendererTest.buildRenderer — kept duplicate rather than
        // shared so each test file is independently runnable from the IDE without surprise
        // bootstrap order.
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
