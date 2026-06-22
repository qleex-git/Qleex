package com.qleex.clientnotes.importing

import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ClientFileParserTest {

    private val parser = ClientFileParser(CsvClientParser(), VCardClientParser(), XlsxClientParser(CsvClientParser()))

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
    fun `routes ZIP-OOXML (xlsx) content to the xlsx parser`() {
        val out = java.io.ByteArrayOutputStream()
        org.apache.poi.xssf.usermodel.XSSFWorkbook().use { wb ->
            val s = wb.createSheet("clients")
            s.createRow(0).also { it.createCell(0).setCellValue("Имя"); it.createCell(1).setCellValue("Телефон") }
            s.createRow(1).also { it.createCell(0).setCellValue("Галина"); it.createCell(1).setCellValue("+79003334455") }
            wb.write(out)
        }
        val res = parser.parse(out.toByteArray())
        assertEquals("Галина", res.rows[0].name)
        assertEquals("+79003334455", res.rows[0].phoneE164)
    }

    @Test
    fun `rejects an empty file`() {
        assertThrows<BusinessRuleException> { parser.parse(ByteArray(0)) }
    }
}
