package com.qleex.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CsvSanitizerTest {

    private fun field(v: String?, delimiter: Char = ';') = CsvSanitizer.field(v, delimiter)

    @Test
    fun `plain text passes through unchanged`() {
        assertEquals("Анна Петрова", field("Анна Петрова"))
    }

    @Test
    fun `null becomes an empty field`() {
        assertEquals("", field(null))
    }

    @Test
    fun `numeric and date cells are untouched`() {
        assertEquals("1500", field("1500"))
        assertEquals("22.06.2026", field("22.06.2026"))
    }

    @Test
    fun `leading equals is neutralized with an apostrophe`() {
        assertEquals("'=1+1", field("=1+1"))
    }

    @Test
    fun `leading plus minus at are neutralized (masked phone, negatives, ranges)`() {
        assertEquals("'+7***", field("+7***"))
        assertEquals("'-2+3", field("-2+3"))
        assertEquals("'@SUM(A1)", field("@SUM(A1)"))
    }

    @Test
    fun `leading tab and CR are neutralized`() {
        assertEquals("'\t=1", field("\t=1")) // tab in a field does not force quoting
        // A raw CR must additionally be quoted (RFC-4180: CR/LF in a field forces quoting), so the
        // neutralized value is wrapped — the leading apostrophe still sits inside the quotes.
        assertEquals("\"'\r=1\"", field("\r=1"))
    }

    @Test
    fun `delimiter forces quoting (no lossy replacement)`() {
        assertEquals("\"a;b\"", field("a;b"))
    }

    @Test
    fun `embedded quote is doubled and the field wrapped`() {
        assertEquals("\"a\"\"b\"", field("a\"b"))
    }

    @Test
    fun `newline forces quoting`() {
        assertEquals("\"line1\nline2\"", field("line1\nline2"))
    }

    @Test
    fun `formula plus delimiter is neutralized THEN quoted`() {
        assertEquals("\"'=a;b\"", field("=a;b"))
    }

    @Test
    fun `HYPERLINK attack payload is neutralized and quoted`() {
        val out = field("=HYPERLINK(\"http://evil\",\"x\")")
        // Leading apostrophe sits INSIDE the wrapping quotes → the cell renders as literal text.
        assertTrue(out.startsWith("\"'="), "must start with quote+apostrophe+equals: $out")
        assertTrue(out.endsWith("\""), "must be quote-wrapped: $out")
        assertTrue(out.contains("\"\"http://evil\"\""), "inner quotes must be doubled: $out")
        // The dangerous sequence `(=` / a cell beginning with `=` must NOT survive un-neutralized.
        assertFalse(out.removePrefix("\"").startsWith("="), "neutralized cell must not start with '='")
    }

    @Test
    fun `custom comma delimiter quotes on comma but not on semicolon`() {
        assertEquals("\"a,b\"", field("a,b", ','))
        assertEquals("a;b", field("a;b", ',')) // ';' is not the delimiter here → no quoting
    }
}
