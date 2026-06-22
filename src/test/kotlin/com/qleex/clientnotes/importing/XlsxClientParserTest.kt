package com.qleex.clientnotes.importing

import com.qleex.common.exception.BusinessRuleException
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream

class XlsxClientParserTest {

    private val parser = XlsxClientParser(CsvClientParser())

    /** Build a real .xlsx (first sheet) in-memory: a header row + data rows of string cells. */
    private fun xlsx(headers: List<String>, vararg rows: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        XSSFWorkbook().use { wb ->
            val sheet = wb.createSheet("clients")
            val h = sheet.createRow(0)
            headers.forEachIndexed { i, v -> h.createCell(i).setCellValue(v) }
            rows.forEachIndexed { r, row ->
                val xr = sheet.createRow(r + 1)
                row.forEachIndexed { i, v -> xr.createCell(i).setCellValue(v) }
            }
            wb.write(out)
        }
        return out.toByteArray()
    }

    @Test
    fun `parses an xlsx reusing the CSV alias-mapping + degrade`() {
        val res = parser.parse(
            xlsx(
                listOf("Имя", "Телефон", "Email"),
                listOf("Анна", "+79001112233", "anna@example.com"),
                listOf("Борис", "89005556677", ""),
            ),
        )
        assertEquals(2, res.totalRows)
        assertEquals("Анна", res.rows[0].name)
        assertEquals("+79001112233", res.rows[0].phoneE164)
        assertEquals("anna@example.com", res.rows[0].email)
        assertEquals("+79005556677", res.rows[1].phoneE164) // 8XXXXXXXXXX → +7XXXXXXXXXX (CSV normalize reused)
    }

    @Test
    fun `degrades a bad phone to name-only (reused CSV degrade)`() {
        val res = parser.parse(xlsx(listOf("name", "phone"), listOf("Аня", "не-телефон")))
        assertEquals("Аня", res.rows[0].name)
        assertNull(res.rows[0].phoneE164)
        assertTrue(res.rows[0].degraded)
    }

    @Test
    fun `rejects a malformed (ZIP-magic but non-OOXML) file with a friendly error, not a 500`() {
        val fakeZip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3, 4, 5, 6, 7, 8)
        val ex = assertThrows<BusinessRuleException> { parser.parse(fakeZip) }
        assertTrue(ex.message!!.contains("Excel"))
    }

    @Test
    fun `rejects an oversize file before reading it`() {
        assertThrows<BusinessRuleException> { parser.parse(ByteArray(CsvClientParser.MAX_FILE_BYTES + 1)) }
    }
}
