package com.qleex.clientnotes.importing

import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class VCardClientParserTest {

    private val parser = VCardClientParser()

    @Test
    fun `parses a vCard — FN to name, TEL to phone, EMAIL to email`() {
        val res = parser.parse(
            """
            BEGIN:VCARD
            VERSION:3.0
            FN:Анна Петрова
            TEL:+79001112233
            EMAIL:anna@example.com
            END:VCARD
            """.trimIndent().toByteArray(),
        )
        assertEquals(1, res.totalRows)
        assertEquals(setOf("VCARD"), res.mappedColumns)
        val r = res.rows[0]
        assertEquals("Анна Петрова", r.name)
        assertEquals("+79001112233", r.phoneE164)
        assertEquals("anna@example.com", r.email)
        assertTrue(r.usable)
    }

    @Test
    fun `degrades a bad phone to name-only without failing`() {
        val res = parser.parse("BEGIN:VCARD\nVERSION:3.0\nFN:Борис\nTEL:не-телефон\nEND:VCARD".toByteArray())
        val r = res.rows[0]
        assertEquals("Борис", r.name)
        assertNull(r.phoneE164)
        assertTrue(r.degraded)
        assertTrue(r.usable)
    }

    @Test
    fun `parses multiple vCards and normalizes 8XXX phones`() {
        val res = parser.parse(
            (
                "BEGIN:VCARD\nVERSION:3.0\nFN:Аня\nTEL:+79001112233\nEND:VCARD\n" +
                    "BEGIN:VCARD\nVERSION:3.0\nFN:Ваня\nTEL:89005556677\nEND:VCARD"
            ).toByteArray(),
        )
        assertEquals(2, res.totalRows)
        assertEquals("+79005556677", res.rows[1].phoneE164) // 8XXXXXXXXXX → +7XXXXXXXXXX
    }

    @Test
    fun `rejects an empty file and a file with no vCards`() {
        assertThrows<BusinessRuleException> { parser.parse(ByteArray(0)) }
        assertThrows<BusinessRuleException> { parser.parse("это не vCard".toByteArray()) }
    }

    @Test
    fun `caps parsed vCards at MAX_ROWS (heap guard) and flags truncation, kept blocks parse intact`() {
        // More than MAX_ROWS tiny records: the pre-parse cap must keep clean block boundaries so the
        // kept cards still parse, cap rows at MAX_ROWS, and flag truncation.
        val n = CsvClientParser.MAX_ROWS + 5
        val sb = StringBuilder(n * 48)
        repeat(n) { i -> sb.append("BEGIN:VCARD\nVERSION:3.0\nFN:Client$i\nTEL:+7900000").append(String.format("%04d", i % 10000)).append("\nEND:VCARD\n") }
        val res = parser.parse(sb.toString().toByteArray())
        assertEquals(CsvClientParser.MAX_ROWS, res.rows.size)
        assertTrue(res.truncated, "a file with more than MAX_ROWS contacts must be flagged truncated")
        assertEquals("Client0", res.rows[0].name, "the first kept block must parse intact after truncation")
    }
}
