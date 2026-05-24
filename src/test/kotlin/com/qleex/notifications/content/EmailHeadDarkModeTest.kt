package com.qleex.notifications.content

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File

/**
 * ADR 0012 Phase 2.4 — asserts that the rendered email `<head>` carries
 * the canonical dark-mode CSS contract and the brand class hooks the
 * 9 conditional rules target.
 *
 * Dark-mode rendering on iOS Mail / Apple Mail / Outlook 2019+ depends on:
 *   1. `<meta name="color-scheme">` declaring the email is dark-aware
 *   2. `<meta name="supported-color-schemes">` listing the supported modes
 *   3. `@media (prefers-color-scheme: dark)` block in <style>
 *   4. Brand class hooks on the relevant sections that the @media block
 *      targets (otherwise the rules don't apply to anything)
 *
 * The MJML baseline's `_partials/head_meta.mjml` declares these. The
 * react-email Layout/HeadMeta combo must emit equivalent declarations
 * for ALL templates (not just pilots — head meta is shared infrastructure).
 *
 * This test reads the COMPILED rx HTML directly + the MJML baseline (via
 * `email-snapshots/`) for structural cross-check.
 */
class EmailHeadDarkModeTest {

    private val rxOutputDir = File("src/main/resources/templates/email-rx")

    /**
     * v2k motif templates that legitimately skip the intro subhead section
     * (heading → InfoCard direct). The shared @media block still declares
     * `.qleex-text-secondary` because other templates use it; the class
     * absence here is by design, not a regression.
     */
    private val NO_SUBHEAD_TEMPLATES: Set<String> = setOf(
        "email-change-alert",
        // -admin and -support variants share the same no-subhead layout — same
        // exemption applies to each role-scoped clone.
        "email-change-alert-admin",
        "email-change-alert-support",
    )

    @TestFactory
    fun `every rx template carries dark-mode meta + media-query + class hooks`(): List<DynamicTest> {
        val rxTemplates = rxOutputDir.listFiles { f -> f.name.endsWith(".html") }
            ?.map { it.name.removeSuffix(".html") }
            ?.sorted()
            ?: emptyList()
        if (rxTemplates.isEmpty()) return emptyList()

        val tests = mutableListOf<DynamicTest>()
        for (template in rxTemplates) {
            tests += DynamicTest.dynamicTest(template) {
                val file = File(rxOutputDir, "$template.html")
                val html = file.readText()

                // 1. Color-scheme meta declarations
                assertTrue(
                    html.contains("name=\"color-scheme\""),
                    "$template: <meta name=\"color-scheme\"> missing — iOS Mail won't honour dark @media",
                )
                assertTrue(
                    html.contains("name=\"supported-color-schemes\""),
                    "$template: <meta name=\"supported-color-schemes\"> missing — Apple Mail dark detection breaks",
                )
                assertTrue(
                    html.contains("content=\"light dark\""),
                    "$template: color-scheme content must be 'light dark' — single-mode declaration disables dark",
                )

                // 2. apple-disable-message-reformatting (iOS Mail breaks
                // layout without it). Not strictly dark-mode but co-located.
                assertTrue(
                    html.contains("name=\"x-apple-disable-message-reformatting\""),
                    "$template: missing x-apple-disable-message-reformatting meta",
                )

                // 3. @media (prefers-color-scheme: dark) rule block. Tolerate
                // both `prefers-color-scheme: dark` and `prefers-color-scheme:dark`
                // (CSS allows either; react-email may emit either).
                assertTrue(
                    html.contains("prefers-color-scheme: dark") ||
                        html.contains("prefers-color-scheme:dark"),
                    "$template: @media (prefers-color-scheme: dark) rule missing — no dark-mode overrides",
                )

                // 4. Brand class hooks the @media block targets. Each class
                // MUST appear in BOTH the @media block (as a selector) AND
                // on at least one element (as a class attribute) — otherwise
                // the rule has nothing to apply to.
                val brandClasses = listOf(
                    "qleex-bg",
                    "qleex-card",
                    "qleex-text",
                    "qleex-text-secondary",
                    "qleex-mute",
                    "qleex-footer-bg",
                    "qleex-divider",
                )
                for (cls in brandClasses) {
                    // Selector in @media: `.qleex-bg { ... }`
                    assertTrue(
                        html.contains(".$cls"),
                        "$template: dark-mode @media block doesn't reference .$cls — selector hook missing",
                    )
                    // Class attribute usage on at least one element. The @media
                    // block is shared infrastructure (declared once in LayoutV2);
                    // some narrow templates legitimately don't use every class
                    // (e.g. email-change-alert after the v2k motif redesign:
                    // heading → InfoCard direct, no intro subhead Section that
                    // would use qleex-text-secondary). The CSS rule still
                    // applies to other templates rendered from the same shell;
                    // declaring it once costs nothing at render time.
                    if (cls == "qleex-text-secondary" && template in NO_SUBHEAD_TEMPLATES) continue
                    assertTrue(
                        Regex("""\bclass="[^"]*\b$cls\b""").containsMatchIn(html),
                        "$template: no element uses class=\"$cls\" — dark-mode rule for .$cls applies to nothing",
                    )
                }

                // 5. The mso-line-height-rule directive (Outlook needs this
                // to honour line-height; co-located with dark-mode CSS).
                assertTrue(
                    html.contains("mso-line-height-rule"),
                    "$template: missing mso-line-height-rule — Outlook collapses line-height",
                )
            }
        }
        return tests
    }

    /**
     * Cross-check against the MJML baseline: every brand class declared in
     * the rx template MUST also exist in at least one MJML baseline
     * snapshot. Catches drift if a future refactor renames `.qleex-card`
     * without updating both branches.
     */
    @TestFactory
    fun `brand class hooks match MJML baseline`(): List<DynamicTest> {
        val baselineDir = File("src/test/resources/email-snapshots")
        if (!baselineDir.exists()) return emptyList()

        // Use the otp-login MJML baseline as a representative — every
        // template includes the same head_meta partial so the class hooks
        // are identical across templates.
        val baseline = File(baselineDir, "otp-login-ru.html")
        if (!baseline.exists()) return emptyList()
        val baselineHtml = baseline.readText()

        // Classes targeted by the dark-mode @media block — present in both
        // branches as CSS selectors. (`qleex-display` and `qleex-text-mso`
        // are class-attribute hooks for font-family / line-height-rule only,
        // not dark-mode selectors, so they appear in `class="..."` attrs but
        // not in CSS rules — excluded from this cross-check.)
        val darkModeClasses = listOf(
            "qleex-bg",
            "qleex-card",
            "qleex-text",
            "qleex-text-secondary",
            "qleex-mute",
            "qleex-footer-bg",
            "qleex-divider",
        )

        return darkModeClasses.map { cls ->
            DynamicTest.dynamicTest(".$cls in MJML baseline") {
                assertTrue(
                    baselineHtml.contains(".$cls"),
                    "MJML baseline missing .$cls — rx output references a class the MJML baseline doesn't declare",
                )
            }
        }
    }
}
