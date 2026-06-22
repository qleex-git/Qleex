package com.qleex.clientnotes.importing

import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ClientFileParserTest {

    private val parser = ClientFileParser(CsvClientParser(), VCardClientParser())

    @Test
    fun `routes CSV content to the CSV parser`() {
        val res = parser.parse("name,phone\nАнна,+79001112233".toByteArray())
        assertTrue(res.mappedColumns.contains("NAME"))
        assertEquals("Анна", res.rows[0].name)
    }

    @Test
    fun `routes vCard content (BEGIN VCARD) to the vCard parser`() {
        val res = parser.parse("BEGIN:VCARD\nVERSION:3.0\nFN:Борис\nTEL:+79002223344\nEND:VCARD".toByteArray())
        assertEquals(setOf("VCARD"), res.mappedColumns)
        assertEquals("Борис", res.rows[0].name)
    }

    @Test
    fun `rejects a ZIP-magic (xlsx) file with a friendly save-as-CSV message`() {
        val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x00) // "PK\x03\x04"
        val ex = assertThrows<BusinessRuleException> { parser.parse(zip) }
        assertTrue(ex.message!!.contains("CSV"))
    }

    @Test
    fun `rejects an empty file`() {
        assertThrows<BusinessRuleException> { parser.parse(ByteArray(0)) }
    }
}
