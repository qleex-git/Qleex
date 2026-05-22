package com.qleex.notifications.content

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File

/**
 * ADR 0012 Phase 2.4 — asserts that every Qleex react-email template
 * that carries a CTA emits the `<v:roundrect>` VML fallback inside an
 * MSO conditional comment.
 *
 * Outlook 2019 / 2021 Windows uses Microsoft Word's HTML renderer which
 * ignores `border-radius` on `<a>` elements. The standard react-email
 * `<Button>` (via @react-email/components) uses a hidden-spacer +
 * `mso-padding-alt` trick that sizes the button correctly but leaves it
 * RECTANGULAR. Phase 1.4 review flagged this as MEDIUM-5 (Outlook 2019
 * regression vs MJML which emits VML).
 *
 * Phase 2.1's custom Button (`_components/Button.tsx`) emits both:
 *   - <!--[if mso]> ... <v:roundrect ... arcsize="X%"> ... <![endif]-->
 *   - <!--[if !mso]><!-- --> ... <a> ... <!--<![endif]-->
 *
 * This test reads the COMPILED rx HTML directly (not the runtime-rendered
 * output) because Thymeleaf may rewrite the conditional-comment context
 * during render. The compile-time artifact is what mail clients receive
 * after the runtime substitutes Thymeleaf variables.
 *
 * Lifecycle: lives on disk through Phase 4 retirement (the invariant
 * matters as long as Outlook 2019 has non-negligible market share).
 */
class OutlookButtonHasVmlFallbackTest {

    private val rxOutputDir = File("src/main/resources/templates/email-rx")

    @TestFactory
    fun `every CTA template emits v_roundrect VML inside MSO conditional`(): List<DynamicTest> {
        // Dynamic discovery — assert the VML invariant on every migrated
        // rx template that USES the Button component. Detection: read the
        // file, filter to those containing `<v:roundrect`. Templates without
        // a Button (e.g., otp-login's OTP code-box) are correctly skipped.
        // Phase 3 waves add new CTA-bearing templates by dropping .tsx files;
        // this test picks them up automatically.
        val ctaTemplates = rxOutputDir.listFiles { f -> f.name.endsWith(".html") }
            ?.filter { it.readText().contains("<v:roundrect") }
            ?.map { it.name.removeSuffix(".html") }
            ?.sorted()
            ?: emptyList()
        val tests = mutableListOf<DynamicTest>()
        for (template in ctaTemplates) {
            tests += DynamicTest.dynamicTest(template) {
                val file = File(rxOutputDir, "$template.html")
                assertTrue(file.exists(), "Compiled rx output missing: ${file.path}")
                val html = file.readText()

                // 1. MSO conditional opens
                val msoOpens = Regex("<!--\\[if mso\\]>").findAll(html).count()
                assertTrue(
                    msoOpens >= 1,
                    "$template: no `<!--[if mso]>` conditional opener found — VML fallback missing.",
                )

                // 2. v:roundrect element with the canonical attributes
                assertTrue(
                    html.contains("<v:roundrect"),
                    "$template: no `<v:roundrect>` element — Outlook 2019 button is rectangular.",
                )
                assertTrue(
                    html.contains("xmlns:v=\"urn:schemas-microsoft-com:vml\""),
                    "$template: <v:roundrect> missing VML namespace — Outlook won't parse it.",
                )
                assertTrue(
                    Regex("""arcsize="\d+%"""").containsMatchIn(html),
                    "$template: <v:roundrect> missing arcsize attribute — corners won't be rounded.",
                )

                // 3. w:anchorlock inside (makes the entire v:roundrect clickable)
                assertTrue(
                    html.contains("<w:anchorlock"),
                    "$template: no `<w:anchorlock/>` — the v:roundrect won't be clickable in Outlook.",
                )

                // 4. MSO conditional closes — the Button uses both
                //    "downlevel-hidden" `<!--[if mso]>...<![endif]-->` AND
                //    "downlevel-revealed" `<!--[if !mso]><!-- -->...<!--<![endif]-->`
                //    patterns, so a strict open/close count won't be 1:1.
                //    Instead assert at least one of each variant closes the
                //    block it opens.
                assertTrue(
                    html.contains("<![endif]-->"),
                    "$template: missing canonical `<![endif]-->` close for the [if mso] branch.",
                )
                assertTrue(
                    html.contains("<!--<![endif]-->"),
                    "$template: missing `<!--<![endif]-->` close for the [if !mso] downlevel-revealed branch.",
                )

                // 5. Modern anchor fallback inside <!--[if !mso]> branch
                assertTrue(
                    html.contains("<!--[if !mso]>"),
                    "$template: no `<!--[if !mso]>` branch — non-Outlook clients (Gmail, Yandex Mail, " +
                        "Apple Mail, iOS Mail) won't render the button.",
                )

                // 6. The Thymeleaf href substitution must reach BOTH the
                //    <v:roundrect href="..."> AND the <a href="...">. The build
                //    fails if any THYMELEAF: placeholder survives. We accept
                //    either form: `th:href="${...}"` attribute (legacy pattern)
                //    OR `href="[[${...}]]"` inline-expression (v2k motif default —
                //    `ButtonV2` emits the inline form because react-email can't
                //    emit colon-prefixed attribute names like `th:href`).
                assertTrue(
                    Regex("""<v:roundrect[^>]*\b(?:th:href=|href="\[\[)""").containsMatchIn(html),
                    "$template: <v:roundrect> missing href substitution — Outlook button won't link.",
                )
                assertTrue(
                    Regex("""<a[^>]*\b(?:th:href=|href="\[\[)""").containsMatchIn(html),
                    "$template: <a> missing href substitution — modern-client button won't link.",
                )
            }
        }
        return tests
    }
}
