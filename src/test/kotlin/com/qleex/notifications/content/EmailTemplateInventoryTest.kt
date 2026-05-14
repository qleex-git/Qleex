package com.qleex.notifications.content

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

    @TestFactory
    fun `every MJML source has a compiled HTML, a plain-text companion, and an EmailPreviewFixtures entry`(): List<DynamicTest> {
        val mjmlNames = mjmlDir
            .listFiles { f -> f.isFile && f.name.endsWith(".mjml") && !f.name.startsWith("_") }
            ?.map { it.nameWithoutExtension }
            ?.sorted()
            .orEmpty()

        require(mjmlNames.isNotEmpty()) {
            "EmailTemplateInventoryTest: no MJML sources found at ${mjmlDir.absolutePath} — " +
                "is the working directory set correctly?"
        }

        return mjmlNames.flatMap { name ->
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
                    val model = runCatching {
                        EmailPreviewFixtures.seedModel(
                            template = name,
                            locale = java.util.Locale.forLanguageTag("ru"),
                            role = "CLIENT",
                        )
                    }
                    assertTrue(
                        model.isSuccess,
                        "EmailPreviewFixtures.seedModel('$name') threw: ${model.exceptionOrNull()?.message}",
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
        val mjmlNames = mjmlDir
            .listFiles { f -> f.isFile && f.name.endsWith(".mjml") && !f.name.startsWith("_") }
            ?.map { it.nameWithoutExtension }
            ?.toSet()
            .orEmpty()

        return EmailPreviewFixtures.ALL_TEMPLATES.map { listed ->
            DynamicTest.dynamicTest("$listed — present in EmailPreviewFixtures.ALL_TEMPLATES has a real MJML file") {
                assertTrue(
                    listed in mjmlNames,
                    "Template '$listed' is in EmailPreviewFixtures.ALL_TEMPLATES but " +
                        "src/main/resources/email-src/$listed.mjml does NOT exist. " +
                        "Either restore the MJML or remove the ALL_TEMPLATES entry + the seedModel branch.",
                )
            }
        }
    }
}
