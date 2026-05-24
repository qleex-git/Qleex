package com.qleex.notifications.content

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

/**
 * PR-27 §13.4 — auto-discovery CI gate. Walks the on-disk MJML source
 * tree and asserts every template is fully wired into the build:
 *
 *   1. Compiled HTML exists at `templates/email/<name>.html`.
 *   2. Plain-text companion exists at `templates/email/<name>.txt`.
 *   3. Template name is registered in [EmailPreviewFixtures.ALL_TEMPLATES]
 *      so the parametrised header / snapshot / accessibility tests
 *      iterate over it (otherwise a new MJML silently ships without
 *      compliance-header verification — Invariant 3 violation in
 *      waiting).
 *   4. i18n keys `<name>.subject` and `<name>.preview` exist in BOTH
 *      `email.properties` (EN default) AND `email_ru.properties`
 *      (RU override). Missing keys cause a render-time exception in
 *      production — the auto-gate catches them at PR time instead of
 *      first prod send. PR-27 review-fix MED-1: corrected from the
 *      stale draft labels (RU default / email_en.properties) which
 *      misnamed both files. The bundle convention block on
 *      [enBundle] / [ruBundle] is the canonical reference.
 *
 * One @Test with a clear failure message listing ALL gaps in one go
 * (rather than one assert-per-template) so a developer adding a
 * template fixes everything in a single iteration. Failure output is
 * sorted by template name + gap kind for diff-friendly review.
 *
 * Why this matters: nothing else in the test suite enforces
 * registration. `EmailHtmlSnapshotTest`, `OutgoingEmailHeadersTest`,
 * `EmailAccessibilityTest` all iterate over `ALL_TEMPLATES` — a new
 * MJML that was never added to the list is silently invisible to
 * those tests. This audit is the only gate that catches the gap.
 *
 * Working-directory note: the test runs from the project root (Gradle
 * default), so `src/main/resources/...` is the canonical path. If
 * the JVM cwd is set elsewhere (e.g. an IDE run config pointed at a
 * sub-directory), the explicit `emailSrcDir.toFile().isDirectory`
 * pre-check throws a clear "wrong cwd" diagnostic instead of letting
 * `Files.list` raise a NoSuchFileException whose stack trace doesn't
 * point at the root cause. PR-27 review-fix LOW-2: the earlier
 * "mjmlFiles.isNotEmpty() catches that" claim was wrong — `Files.list`
 * never returns on a missing path, so the assertion never ran.
 *
 * Layout convention: all standalone templates MUST live at the top
 * level of `email-src/`. Subdirectory grouping (e.g.
 * `email-src/booking/confirmed.mjml`) is NOT supported — the
 * non-recursive `Files.list` would silently miss those, defeating
 * the entire point of this audit. PR-27 review-fix MED-2: the
 * `requireFlatLayout` block enforces this so a future restructure
 * fails loudly instead of silently widening the test-coverage gap.
 * The single `_partials/` subdirectory is the documented exception
 * (shared MJML fragments included by templates, never invoked
 * standalone).
 */
class EmailTemplateRegistryAuditTest {

    private val emailSrcDir = Path.of("src/main/resources/email-src")
    private val compiledDir = Path.of("src/main/resources/templates/email")

    // Bundle naming follows Spring's MessageSource convention:
    //  - `email.properties` = DEFAULT bundle (English; loaded as fallback
    //    by ResourceBundleMessageSource when the locale-specific override
    //    is missing).
    //  - `email_ru.properties` = RU override (active for the dominant
    //    user locale via User.preferredLanguage = RU default).
    // Plan §15 documents this layout — "BOTH email.properties (EN
    // default) AND email_ru.properties (RU override)".
    private val enBundle = Path.of("src/main/resources/messages/email/email.properties")
    private val ruBundle = Path.of("src/main/resources/messages/email/email_ru.properties")

    @Test
    fun `every MJML template under email-src is fully wired (compiled HTML + plain-text + ALL_TEMPLATES + RU+EN i18n keys)`() {
        // PR-27 review-fix LOW-2: pre-check the directory exists BEFORE
        // calling Files.list (which throws NoSuchFileException on a
        // missing path with a stack trace that doesn't point at the cwd
        // mistake). Failing here gives the operator a clear "you ran
        // this from the wrong directory" message.
        assertTrue(emailSrcDir.toFile().isDirectory) {
            "MJML source directory not found at relative path '$emailSrcDir' — " +
                "test must run from project root (current working directory: ${Path.of("").toAbsolutePath()})"
        }

        // PR-27 review-fix MED-2: enforce flat layout. The non-recursive
        // Files.list below misses subdirectory templates. If a future
        // refactor groups templates into folders (e.g. email-src/booking/
        // *.mjml), the audit would silently skip them — defeating the
        // entire point of this gate. `_partials/` is the documented
        // exception (MJML fragments included by other templates).
        val unexpectedSubdirs = Files.list(emailSrcDir).use { stream ->
            stream.filter { it.toFile().isDirectory && it.name != "_partials" }.toList()
        }
        assertTrue(unexpectedSubdirs.isEmpty()) {
            "email-src/ must be flat (only `_partials/` subdirectory allowed). " +
                "Found unexpected subdirectory layout: ${unexpectedSubdirs.map { it.name }}. " +
                "If you need template grouping, EXTEND this audit to recurse first — " +
                "do not add subdirectories without updating the file walk."
        }

        // Walk only the top-level directory (NOT recurse into _partials/
        // which contains MJML fragments included by other templates,
        // not standalone templates the renderer ever invokes).
        val mjmlFiles = Files.list(emailSrcDir).use { stream ->
            stream
                .filter { it.isRegularFile() && it.name.endsWith(".mjml") }
                .toList()
                .sortedBy { it.name }
        }

        // Defence-in-depth: even with the directory pre-check + flat-
        // layout guard, an empty email-src/ would silently pass. This
        // catches the "directory exists but is empty" edge case (which
        // would also be a regression worth flagging).
        assertTrue(mjmlFiles.isNotEmpty()) {
            "No MJML files found at $emailSrcDir — directory exists but is empty"
        }

        val registered = EmailPreviewFixtures.ALL_TEMPLATES.toSet()
        val ruProps = loadProperties(ruBundle)
        val enProps = loadProperties(enBundle)

        val gaps = mutableListOf<String>()

        for (mjml in mjmlFiles) {
            val name = mjml.nameWithoutExtension

            // Gap 1 — compiled HTML output.
            val html = compiledDir.resolve("$name.html")
            if (!html.isRegularFile()) {
                gaps.add("$name → MISSING compiled HTML at $html (run `./gradlew compileEmailTemplates`)")
            }

            // Gap 2 — plain-text companion.
            val txt = compiledDir.resolve("$name.txt")
            if (!txt.isRegularFile()) {
                gaps.add("$name → MISSING plain-text companion at $txt (hand-written; not auto-generated)")
            }

            // Gap 3 — registration in EmailPreviewFixtures.ALL_TEMPLATES.
            if (name !in registered) {
                gaps.add(
                    "$name → NOT in EmailPreviewFixtures.ALL_TEMPLATES — " +
                        "header / snapshot / accessibility tests will silently skip this template",
                )
            }

            // Gap 4 — i18n keys in BOTH bundles. Renderer throws on
            // missing keys at runtime; catching at PR time avoids the
            // first-send-blow-up failure mode.
            val subjectKey = "$name.subject"
            val previewKey = "$name.preview"
            for ((bundleName, props) in listOf("email.properties (EN default)" to enProps, "email_ru.properties (RU)" to ruProps)) {
                if (!props.containsKey(subjectKey)) {
                    gaps.add("$name → MISSING i18n key `$subjectKey` in $bundleName")
                }
                if (!props.containsKey(previewKey)) {
                    gaps.add("$name → MISSING i18n key `$previewKey` in $bundleName")
                }
            }

            // Gap 5 — PurposeCategory mapping (PR-32 §7.1). Renderer auto-injects
            // `reasonForReceipt` from `footer.reason.<category>`. A new template
            // without a category mapping makes EmailTemplateRenderer.render
            // throw at the first send — catch it at PR time.
            if (name !in EmailTemplateRenderer.PurposeCategory.knownTemplates()) {
                gaps.add(
                    "$name → NOT mapped in EmailTemplateRenderer.PurposeCategory.TEMPLATE_CATEGORIES — " +
                        "152-ФЗ purpose disclosure can't be auto-injected",
                )
            }
        }

        // Reverse-direction Gap 5b: a TEMPLATE_CATEGORIES entry without a
        // corresponding source file (MJML or RX) is dead code. Catches renames
        // + deletions that silently leave the map stale. ADR 0012 — react-email
        // migration adds .tsx as an equally valid source.
        val mjmlNames = mjmlFiles.map { it.nameWithoutExtension }.toSet()
        val rxNames = java.io.File("src/main/resources/email-src-rx")
            .listFiles { f -> f.name.endsWith(".tsx") && !f.name.startsWith("_") }
            ?.map { it.nameWithoutExtension }?.toSet().orEmpty()
        val sourceNames = mjmlNames + rxNames
        val orphaned = EmailTemplateRenderer.PurposeCategory.knownTemplates() - sourceNames
        orphaned.forEach { tpl ->
            gaps.add("$tpl → listed in PurposeCategory.TEMPLATE_CATEGORIES but has no source file (no MJML nor RX — rename / deletion left a stale entry)")
        }

        assertTrue(gaps.isEmpty()) {
            buildString {
                appendLine("Email template registry has ${gaps.size} unresolved gap(s):")
                gaps.sorted().forEach { appendLine("  - $it") }
                appendLine()
                appendLine("Adding a new template? Walk through:")
                appendLine("  1. MJML source — src/main/resources/email-src/<name>.mjml")
                appendLine("  2. Compile — ./gradlew compileEmailTemplates  (output IS committed)")
                appendLine("  3. Plain-text — templates/email/<name>.txt  (hand-written companion)")
                appendLine("  4. i18n — both email.properties (EN default) AND email_ru.properties (RU override), keys: <name>.subject + <name>.preview")
                appendLine("  5. Register — add `\"<name>\",` to EmailPreviewFixtures.ALL_TEMPLATES")
                appendLine("  6. Fixture — seed model in EmailPreviewFixtures.modelFor(<name>) so the snapshot test renders")
            }
        }
    }

    private fun loadProperties(path: Path): Properties {
        val props = Properties()
        Files.newInputStream(path).use { input ->
            // Java Properties#load reads ISO-8859-1 by default, but our bundles
            // are UTF-8 (Cyrillic content). Use Reader-based load to get the
            // right charset interpretation.
            input.reader(Charsets.UTF_8).use { reader -> props.load(reader) }
        }
        return props
    }
}
