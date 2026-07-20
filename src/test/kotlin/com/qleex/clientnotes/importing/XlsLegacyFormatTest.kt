package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.enums.ImportSource
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

/**
 * Legacy `.xls` (OLE2), end to end through the real router.
 *
 * The UI has offered `.xls` since Фаза 0, but only ZIP/OOXML was routed to the Excel parser, so an
 * old-format book fell through to the CSV parser, which read the binary as text and answered
 * "не распознаны колонки". The master most likely to hit that is the one following our own
 * instructions: Арника publishes its client template ONLY as `ШаблонКлиенты.xls`.
 */
class XlsLegacyFormatTest {

    private val parser = ClientFileParser(
        csvClientParser = CsvClientParser(),
        vCardClientParser = VCardClientParser(),
        xlsxClientParser = XlsxClientParser(CsvClientParser()),
    )

    /** An .xls shaped like Арника's export: ФИО split across three columns, header on row 1. */
    private fun arnicaStyleXls(): ByteArray = HSSFWorkbook().use { wb ->
        val sheet = wb.createSheet("Клиенты")
        val header = sheet.createRow(0)
        listOf("Фамилия", "Имя", "Отчество", "Телефон", "E-mail").forEachIndexed { i, t ->
            header.createCell(i).setCellValue(t)
        }
        val row = sheet.createRow(1)
        listOf("Кузнецова", "Мария", "Ивановна", "+7 900 111-22-33", "maria@example.com")
            .forEachIndexed { i, v -> row.createCell(i).setCellValue(v) }

        ByteArrayOutputStream().use { out ->
            wb.write(out)
            out.toByteArray()
        }
    }

    @Test
    fun `an xls workbook is parsed, not mistaken for a CSV`() {
        val result = parser.parse(arnicaStyleXls())

        assertEquals(1, result.rows.size)
        val client = result.rows.single()
        // Official order, composed from the three columns — the whole point of Фаза 2's G5 work.
        assertEquals("Кузнецова Мария Ивановна", client.name)
        assertEquals("+79001112233", client.phoneE164)
        assertEquals("maria@example.com", client.email)
        assertTrue(client.usable)
    }

    @Test
    fun `the audit records XLS, not XLSX — the two are different files on the master's disk`() {
        assertEquals(ImportSource.XLS, parser.detectFormat(arnicaStyleXls()))
    }

    @Test
    fun `a modern xlsx is still reported as XLSX`() {
        val xlsx = org.apache.poi.xssf.usermodel.XSSFWorkbook().use { wb ->
            wb.createSheet("Клиенты").createRow(0).createCell(0).setCellValue("Имя")
            ByteArrayOutputStream().use { out ->
                wb.write(out)
                out.toByteArray()
            }
        }

        assertEquals(ImportSource.XLSX, parser.detectFormat(xlsx))
    }
}
