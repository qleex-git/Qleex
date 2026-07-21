package com.qleex.architecture

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.data.jpa.repository.query.DeclaredQuery
import org.springframework.data.jpa.repository.query.PreprocessedQuery
import java.io.File

/**
 * Startup gate: **every `@Query` string must contain an EVEN number of single quotes.**
 *
 * ## The defect this exists for
 *
 * On `master` (`0fff8529`) the application did not start: three possessive apostrophes
 * (`master's own`, `master's real grid`, `master's real candidate starts`) sat inside
 * `--` comments of the native `searchMasters` query in `MasterProfileRepository`. Spring
 * Data's `PreprocessedQuery$ParameterBindingParser` runs over the ENTIRE query string and
 * does **not** skip SQL comments, so an odd number of `'` opens a phantom string literal:
 * `QueryCreationException` → `IllegalArgumentException: The string <…>` → the repository
 * bean is never created → no context, no app.
 *
 * ## Why 7092 tests did not catch it
 *
 * Repository query strings are only parsed when the repository BEAN is built, i.e. when a
 * Spring context loads. The context-loading tests live in the separate `integrationTest`
 * source set (Testcontainers, needs Docker); `./gradlew test` — the only thing CI runs —
 * excludes them, and unit tests mock repositories, so the string was never parsed.
 *
 * ## Why an even-quote count is the right predicate
 *
 * It is exactly the invariant the parser needs: quotes in SQL are only ever balanced —
 * a literal opens and closes (`'CANCELLED'`), the empty literal is two (`''`), and SQL's
 * own escape for a quote inside a literal is also two (`'it''s'`). An odd count therefore
 * cannot occur in valid SQL and always means an unterminated literal to the parser,
 * wherever it sits: comment, literal or identifier. That is why the whole query is checked
 * and not just its comments.
 *
 * The check is deliberately source-based (not reflection over annotations): it needs no
 * Spring context, no Docker and no classpath scanning, so it runs in the plain `test`
 * task — the set CI actually executes.
 *
 * ## What this gate does NOT cover
 *
 * Only this one failure mode. A `@Query` can still be malformed in a dozen other ways that
 * only surface when the repository bean is built — the honest full check remains a
 * context-loading test, and those live in `integrationTest`. See the report/runbook note:
 * CI should run `integrationTest` too.
 */
class NativeQueryQuoteBalanceTest {

    private val mainSources = File("src/main/kotlin")
    private val fixtures = File("src/test/kotlin/com/qleex/architecture/fixtures/query")

    // ── the gate ─────────────────────────────────────────────────────────────

    @Test
    fun `every @Query in main sources has balanced single quotes`() {
        val queries = QueryLiteralScanner.scan(mainSources)

        // Sanity floor: if the extractor ever silently stops matching (a Kotlin syntax
        // change, a refactor of the annotation shape), "no violations" would be a lie.
        assertTrue(
            queries.size > 200,
            "extractor found only ${queries.size} @Query literals in ${mainSources.path} — it is broken, not the codebase clean",
        )

        val offenders = queries.filter { it.hasOddQuoteCount }
        assertTrue(
            offenders.isEmpty(),
            buildString {
                appendLine("These @Query strings contain an ODD number of single quotes.")
                appendLine("Spring Data parses the WHOLE string (comments included) and will fail")
                appendLine("to create the repository bean — the app will not start:")
                offenders.forEach { appendLine("  ${it.file}:${it.line} (${it.quoteCount} quotes)") }
            },
        )
    }

    // ── proof the gate is not decorative ─────────────────────────────────────

    @Test
    fun `the gate flags the verbatim pre-fix fragment that broke the app`() {
        val found = QueryLiteralScanner.scan(fixtures)
        val offenders = found.filter { it.hasOddQuoteCount }

        assertEquals(
            1, offenders.size,
            "expected exactly the UnbalancedQuoteFixture query to be flagged, got: " +
                offenders.joinToString { "${it.file}:${it.line}" },
        )
        assertTrue(
            offenders.single().file.endsWith("UnbalancedQuoteFixture.kt"),
            "flagged the wrong file: ${offenders.single().file}",
        )
        // Three possessive apostrophes plus the balanced quotes of the query itself.
        assertEquals(3, offenders.single().quoteCount)
    }

    @Test
    fun `legal SQL quote shapes are not false positives`() {
        val balanced = QueryLiteralScanner.scan(fixtures)
            .filter { it.file.endsWith("BalancedQuoteFixture.kt") }

        assertEquals(2, balanced.size, "both fixture queries must be extracted")
        assertTrue(
            balanced.none { it.hasOddQuoteCount },
            "escaped quotes ('') and empty literals must not trip the gate: " +
                balanced.filter { it.hasOddQuoteCount }.joinToString { "${it.file}:${it.line}" },
        )
    }

    // ── the stronger, still Docker-free check: run the REAL parser ───────────

    /**
     * Feeds every extracted query to `PreprocessedQuery.parse` — the exact Spring Data
     * component whose `ParameterBindingParser` threw on `master`. It is public API
     * (`spring-data-jpa` 4.0.5), needs no `EntityManagerFactory`, no `DataSource` and no
     * Docker, and it validates far more than quote balance: every parameter-binding form
     * (`:name`, `?1`, SpEL `:#{…}`, LIKE-expansion) has to be well-formed.
     *
     * It is NOT a substitute for a context-loading test — it does not build repository
     * metadata, resolve return types or validate the SQL/JPQL grammar. Those still only
     * happen in `integrationTest`.
     */
    @Test
    fun `every @Query parses through Spring Data's own binding parser`() {
        val failures = QueryLiteralScanner.scan(mainSources).mapNotNull { found ->
            val declared = if (found.isNative) {
                DeclaredQuery.nativeQuery(found.query)
            } else {
                DeclaredQuery.jpqlQuery(found.query)
            }
            runCatching { PreprocessedQuery.parse(declared) }
                .exceptionOrNull()
                ?.let { "${found.file}:${found.line} — ${it::class.simpleName}: ${it.message?.take(160)}" }
        }

        assertTrue(
            failures.isEmpty(),
            buildString {
                appendLine("These @Query strings do not survive Spring Data's parameter-binding parser.")
                appendLine("The repository bean would fail to build and the application would not start:")
                failures.forEach { appendLine("  $it") }
            },
        )
    }

    @Test
    fun `the binding parser check is not decorative either`() {
        val broken = QueryLiteralScanner.scan(fixtures).single { it.hasOddQuoteCount }
        assertThrows<Exception> {
            PreprocessedQuery.parse(DeclaredQuery.nativeQuery(broken.query))
        }
    }

    @Test
    fun `the extractor handles both raw and single-line string literals`() {
        val byFile = QueryLiteralScanner.scan(fixtures).groupBy { File(it.file).name }

        assertEquals(1, byFile.getValue("UnbalancedQuoteFixture.kt").size)
        assertEquals(2, byFile.getValue("BalancedQuoteFixture.kt").size)
        // The single-line JPQL one — proves the non-raw branch of the extractor works.
        assertTrue(
            byFile.getValue("BalancedQuoteFixture.kt").any { it.query.startsWith("SELECT b FROM Booking b") },
        )
    }
}

/**
 * Extracts the string literal of every `@Query(...)` annotation from Kotlin sources.
 *
 * Handles both shapes the codebase uses: a raw `\"\"\"…\"\"\"` block (with or without a
 * `value =` label and a trailing `nativeQuery = true`) and a plain `"…"` literal.
 */
internal object QueryLiteralScanner {

    data class Found(val file: String, val line: Int, val query: String, val isNative: Boolean) {
        val quoteCount: Int get() = query.count { it == '\'' }
        val hasOddQuoteCount: Boolean get() = quoteCount % 2 != 0
    }

    private const val ANNOTATION = "@Query"

    fun scan(root: File): List<Found> =
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { scanFile(it) }
            .toList()

    private fun scanFile(file: File): List<Found> {
        val text = file.readText()
        val results = mutableListOf<Found>()
        var searchFrom = 0
        while (true) {
            val at = text.indexOf(ANNOTATION, searchFrom)
            if (at < 0) break
            searchFrom = at + ANNOTATION.length
            // Bound the literal search by the NEXT annotation, so a `@Query` without a
            // literal (impossible today) can never swallow the following method's query.
            val bound = text.indexOf(ANNOTATION, searchFrom).let { if (it < 0) text.length else it }
            val quoteAt = text.indexOf('"', searchFrom)
            if (quoteAt < 0 || quoteAt >= bound) continue

            val query = if (text.startsWith("\"\"\"", quoteAt)) {
                val end = text.indexOf("\"\"\"", quoteAt + 3)
                if (end < 0) continue
                text.substring(quoteAt + 3, end)
            } else {
                readSingleLineLiteral(text, quoteAt) ?: continue
            }
            // `nativeQuery = true` may sit before OR after the literal inside the same
            // annotation — look at the whole annotation region, capped so the next
            // declaration can never be mistaken for part of it.
            val regionEnd = minOf(quoteAt + query.length + 200, bound)
            val region = text.substring(at, maxOf(regionEnd, at))
            results += Found(
                file = file.path,
                line = text.substring(0, quoteAt).count { it == '\n' } + 1,
                query = query,
                isNative = region.replace(" ", "").contains("nativeQuery=true"),
            )
        }
        return results
    }

    private fun readSingleLineLiteral(text: String, openAt: Int): String? {
        val sb = StringBuilder()
        var i = openAt + 1
        while (i < text.length) {
            when (val c = text[i]) {
                '\\' -> { if (i + 1 < text.length) sb.append(text[i + 1]); i += 2 }
                '"' -> return sb.toString()
                '\n' -> return null // unterminated on this line — not a literal we understand
                else -> { sb.append(c); i++ }
            }
        }
        return null
    }
}
