package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.enums.ImportColumn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImportTemplateServiceTest {

    private val service = ImportTemplateService()
    private val csvParser = CsvClientParser()
    private val xlsxParser = XlsxClientParser(csvParser)

    /**
     * The template is only useful if OUR OWN importer reads it back perfectly — a template whose
     * headers drift from [HeaderMatcher] would silently drop columns for every master who used it.
     */
    @Test
    fun `every template header is recognised by the matcher`() {
        (ImportTemplateService.HEADERS + ImportTemplateService.VISIT_HEADERS).forEach { header ->
            assertTrue(HeaderMatcher.match(header) != null, "template header not recognised: «$header»")
        }
        // The client template covers the whole client card; SERVICE belongs to the visit-history
        // template instead, so the two together account for every column.
        assertEquals(ImportColumn.entries.size - 1, ImportTemplateService.HEADERS.size)
        assertTrue(ImportColumn.SERVICE.label in ImportTemplateService.VISIT_HEADERS)
    }

    @Test
    fun `the CSV template round-trips through the parser with the example row intact`() {
        val res = csvParser.parse(service.csv())

        assertEquals(2, res.totalRows)
        assertTrue(res.mappedColumns.containsAll(ImportColumn.entries.filter { it != ImportColumn.SERVICE }.map { it.name }))
        val anna = res.rows[0]
        assertEquals("Петрова Анна Сергеевна", anna.name) // Фамилия Имя Отчество, composed
        assertEquals("+79001234567", anna.phoneE164)
        assertEquals("anna@example.com", anna.email)
        assertEquals(12, anna.visitCount)
        assertEquals(1_500_000L, anna.spendKopecks)
        // The example must be clean — a template that imports with warnings teaches the wrong format.
        assertTrue(res.rows.none { it.degraded }, "example rows must parse without issues")
    }

    @Test
    fun `the visit-history template round-trips and carries only visit columns`() {
        val res = csvParser.parse(service.csv(com.qleex.clientnotes.importing.enums.ImportMode.VISITS))
        assertEquals(2, res.totalRows)
        assertEquals("+79001234567", res.rows[0].phoneE164)
        assertEquals("Стрижка", res.rows[0].serviceName)
        assertEquals(250_000L, res.rows[0].spendKopecks)
        assertTrue(res.rows.none { it.degraded })
    }

    @Test
    fun `the xlsx template round-trips too and carries a help sheet`() {
        val bytes = service.xlsx()
        val shape = xlsxParser.shape(bytes)
        assertEquals(listOf("Клиенты", "Инструкция"), shape.sheets.map { it.name })

        val res = xlsxParser.parse(bytes)
        assertEquals(2, res.totalRows)
        assertEquals("Петрова Анна Сергеевна", res.rows[0].name)
        assertEquals("+79001234567", res.rows[0].phoneE164)
        // Sheet choice must land on «Клиенты», not on the prose «Инструкция» sheet.
        assertEquals(0, res.sheetIndex)
    }
}
