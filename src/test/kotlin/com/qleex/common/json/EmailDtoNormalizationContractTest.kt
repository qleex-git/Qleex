package com.qleex.common.json

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Repo contract: every request field that carries an email address is normalised at the
 * deserialization edge.
 *
 * Without this guard the fix for the 2026-07-27 registration bug decays the moment someone adds a
 * new endpoint — `@field:Email` alone answers a phone-dirtied address with a bare 400, which on the
 * web surfaced as a permanently dim «Получить код» button and, on mobile, would be an unexplained
 * error with no way for the user to recover.
 *
 * Source-scanning rather than reflective (same approach as `NativeQueryQuoteBalanceTest`) so it
 * needs no extra dependency and points at the file to edit. If it fails, add above the field:
 *
 * ```kotlin
 * @JsonDeserialize(using = NormalizedEmailDeserializer::class)
 * ```
 */
class EmailDtoNormalizationContractTest {

    private val sourceRoot = File("src/main/kotlin")

    /**
     * Fields annotated `@field:Email` that are NOT client-supplied addresses would go here, each
     * with a reason. Empty on purpose: today every `@field:Email` in the codebase sits on an
     * inbound request DTO.
     */
    private val exempt = emptySet<String>()

    @Test
    fun `every email field on a request DTO deserialises through NormalizedEmailDeserializer`() {
        val offenders = mutableListOf<String>()

        sourceRoot.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            val lines = file.readLines()
            lines.forEachIndexed { index, line ->
                if (line.trim() != "@field:Email") return@forEachIndexed

                // Walk forward to the property declaration, collecting the annotations in between.
                var cursor = index + 1
                val annotations = mutableListOf<String>()
                while (cursor < lines.size && lines[cursor].trim().startsWith("@")) {
                    annotations += lines[cursor].trim()
                    cursor++
                }
                val declaration = lines.getOrNull(cursor)?.trim().orEmpty()
                val fieldName = Regex("val (\\w+)").find(declaration)?.groupValues?.get(1) ?: declaration
                val id = "${file.name}:${index + 1} $fieldName"
                if (id in exempt) return@forEachIndexed

                val normalised = annotations.any { it.contains("NormalizedEmailDeserializer") }
                if (!normalised) offenders += id
            }
        }

        assertThat(offenders)
            .describedAs(
                "add @JsonDeserialize(using = NormalizedEmailDeserializer::class) above the field — " +
                    "see com.qleex.common.json.EmailNormalization",
            )
            .isEmpty()
    }

    @Test
    fun `the scan actually finds the known email fields — guards against a silently empty sweep`() {
        val emailFieldCount = sourceRoot.walkTopDown()
            .filter { it.extension == "kt" }
            .sumOf { file -> file.readLines().count { it.trim() == "@field:Email" } }

        assertThat(emailFieldCount)
            .describedAs("a zero-match scan would make the contract test vacuously green")
            .isGreaterThanOrEqualTo(9)
    }
}
