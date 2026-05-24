package com.qleex.notifications.content

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File

/**
 * PR-22 plan §13.4 — inventory consistency between three independent
 * surfaces every template touches:
 *
 *  1. **MJML source** — `src/main/resources/email-src/<name>.mjml`
 *  2. **Compiled HTML + plain-text** — `src/main/resources/templates/email/<name>.{html,txt}`
 *  3. **Render fixture** — `EmailPreviewFixtures.ALL_TEMPLATES` + the matching
 *     `seedModel` branch (so the operator preview AND the snapshot test both
 *     find a fixture for the template)
 *
 * Build-time checks (`scripts/build-email-templates.js`) enforce
 * [1] → [2] (every MJML produces an HTML, every HTML has a sibling .txt)
 * but DON'T cover the [1] → [3] direction. A developer who adds a new
 * MJML template without updating `EmailPreviewFixtures.ALL_TEMPLATES`
 * gets a green build — the operator-facing preview surface and the
 * snapshot regression check silently miss the new template until
 * someone notices.
 *
 * This test surfaces inventory drift in any direction at unit-test time,
 * before a release.
 */
class EmailTemplateInventoryTest {

    private val mjmlDir = File("src/main/resources/email-src")
    private val compiledDir = File("src/main/resources/templates/email")

    // ADR 0012 — react-email parallel pipeline. RX-only templates have NO
    // MJML source; the inventory rules below accept either presence.
    private val rxSourceNames: Set<String> by lazy {
        File("src/main/resources/email-src-rx")
            .listFiles { f -> f.isFile && f.name.endsWith(".tsx") && !f.name.startsWith("_") }
            ?.map { it.nameWithoutExtension }
            ?.toSet()
            .orEmpty()
    }

    /**
     * PR-22 review-fix HIGH-2: shared lazy field so the forward + reverse
     * @TestFactory methods consume the SAME filtered set. Extracting prevents
     * filter drift — a future addition like `!f.name.endsWith(".mjml.disabled")`
     * lands in one place and both factories see it.
     */
    private val mjmlNames: Set<String> by lazy {
        val found = mjmlDir
            .listFiles { f -> f.isFile && f.name.endsWith(".mjml") && !f.name.startsWith("_") }
            ?.map { it.nameWithoutExtension }
            ?.toSet()
            .orEmpty()
        check(found.isNotEmpty()) {
            "EmailTemplateInventoryTest: no MJML sources found at ${mjmlDir.absolutePath} — " +
                "is the working directory set correctly?"
        }
        found
    }

    @TestFactory
    fun `every MJML source has a compiled HTML, a plain-text companion, and an EmailPreviewFixtures entry`(): List<DynamicTest> {
        return mjmlNames.sorted().flatMap { name ->
            listOf(
                DynamicTest.dynamicTest("$name — compiled .html exists at templates/email/") {
                    val html = File(compiledDir, "$name.html")
                    assertTrue(
                        html.exists(),
                        "Missing compiled HTML for $name — run `./gradlew compileEmailTemplates`",
                    )
                },
                DynamicTest.dynamicTest("$name — plain-text companion .txt exists at templates/email/") {
                    val txt = File(compiledDir, "$name.txt")
                    assertTrue(
                        txt.exists(),
                        "Missing plain-text companion for $name. Add src/main/resources/templates/email/$name.txt — " +
                            "the multipart/alternative body falls back to this for text-only mail clients.",
                    )
                },
                DynamicTest.dynamicTest("$name — listed in EmailPreviewFixtures.ALL_TEMPLATES") {
                    assertTrue(
                        name in EmailPreviewFixtures.ALL_TEMPLATES,
                        "Template '$name' is NOT in EmailPreviewFixtures.ALL_TEMPLATES. The snapshot test + " +
                            "operator preview surface (/internal/email-preview) won't see it. Add the entry " +
                            "AND a `seedModel` branch in EmailPreviewFixtures.kt.",
                    )
                },
                DynamicTest.dynamicTest("$name — EmailPreviewFixtures.seedModel returns a model (no UnknownTemplateError)") {
                    // The ALL_TEMPLATES check above guarantees the listing
                    // is right, but `seedModel`'s `else -> error(...)` is
                    // a separate map. A template can be in ALL_TEMPLATES
                    // (intent) yet missing from the seedModel `when`
                    // branches (forgotten implementation). Pin both.
                    //
                    // PR-22 review-fix MED-2: assertDoesNotThrow surfaces the
                    // full exception type + stack trace in the failure
                    // output, vs runCatching which loses everything except
                    // the message string.
                    assertDoesNotThrow(
                        {
                            EmailPreviewFixtures.seedModel(
                                template = name,
                                locale = java.util.Locale.forLanguageTag("ru"),
                                role = "CLIENT",
                            )
                        },
                        "EmailPreviewFixtures.seedModel('$name') threw — likely missing from the " +
                            "when branches in EmailPreviewFixtures.kt",
                    )
                },
            )
        }
    }

    @TestFactory
    fun `every EmailPreviewFixtures-listed template has a real MJML source`(): List<DynamicTest> {
        // Reverse direction: catches the case where someone removed an
        // MJML file but forgot to remove the ALL_TEMPLATES entry. Keeps
        // the operator preview from offering "this template" links that
        // 404 at render time.
        //
        // PR-22 review-fix HIGH-2: shares the `mjmlNames` lazy field with
        // the forward factory so the filter predicate lives in one place.
        return EmailPreviewFixtures.ALL_TEMPLATES.map { listed ->
            DynamicTest.dynamicTest("$listed — present in EmailPreviewFixtures.ALL_TEMPLATES has an MJML or RX source") {
                assertTrue(
                    listed in mjmlNames || listed in rxSourceNames,
                    "Template '$listed' is in EmailPreviewFixtures.ALL_TEMPLATES but neither " +
                        "src/main/resources/email-src/$listed.mjml NOR " +
                        "src/main/resources/email-src-rx/$listed.tsx exists. " +
                        "Either restore the source or remove the ALL_TEMPLATES entry + the seedModel branch.",
                )
            }
        }
    }
}
