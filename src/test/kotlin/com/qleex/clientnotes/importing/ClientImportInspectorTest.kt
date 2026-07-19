package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.enums.ImportColumn
import com.qleex.clientnotes.importing.enums.ImportMode
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ClientImportInspectorTest {

    private val csvParser = CsvClientParser()
    private val xlsxParser = XlsxClientParser(csvParser)
    private val fileParser = ClientFileParser(csvParser, VCardClientParser(), xlsxParser)

    private fun inspector(enabled: Boolean = true) =
        ClientImportInspector(fileParser, csvParser, xlsxParser, ImportProperties(enabled = enabled))

    @Test
    fun `describes a plain CSV — columns, samples and the auto guess`() {
        val csv = "Имя;Телефон;Штрихкод\nАнна;+79001234567;A-1\nОльга;+79001112233;B-2"
        val res = inspector().inspect(csv.toByteArray())

        assertEquals(ImportSource.CSV, res.format)
        assertEquals(0, res.headerRow)
        assertTrue(res.sheets.isEmpty())
        assertTrue(res.columnMappingSupported)
        assertTrue(res.mappable)

        assertEquals(listOf("Имя", "Телефон", "Штрихкод"), res.columns.map { it.header })
        assertEquals(listOf("Анна", "Ольга"), res.columns[0].samples)
        assertEquals(ImportColumn.NAME, res.columns[0].autoMapped)
        assertEquals(ImportColumn.PHONE, res.columns[1].autoMapped)
        // An unknown column must come back UNMAPPED rather than force-fitted — the master decides.
        assertEquals(null, res.columns[2].autoMapped)
        assertEquals(mapOf(0 to ImportColumn.NAME, 1 to ImportColumn.PHONE), res.autoMapping)
    }

    @Test
    fun `flags a file whose columns cannot be guessed as needing manual mapping, not as an error`() {
        // The dead end this whole stage exists to prevent: unknown headers must still inspect fine.
        val res = inspector().inspect("Столбец А;Столбец Б\nАнна;+79001234567".toByteArray())
        assertFalse(res.mappable)
        assertTrue(res.autoMapping.isEmpty())
        assertEquals(listOf("Анна"), res.columns[0].samples)
    }

    @Test
    fun `honours an explicit header row and re-reads columns from it`() {
        val csv = "Отчёт;;\nИмя;Телефон;Штрихкод\nАнна;+79001234567;A-1"
        val res = inspector().inspect(csv.toByteArray(), ImportMapping(headerRow = 1))
        assertEquals(1, res.headerRow)
        assertEquals(ImportColumn.NAME, res.columns[0].autoMapped)
        assertEquals(listOf("Анна"), res.columns[0].samples)
    }

    @Test
    fun `detects the header row under a title block and offers alternatives`() {
        val csv = "Список клиентов;;\nза период;;\nИмя;Телефон;Штрихкод\nАнна;+79001234567;A-1"
        val res = inspector().inspect(csv.toByteArray())
        assertEquals(2, res.headerRow)
        assertTrue(res.headerRowCandidates.contains(2))
    }

    /** Regression: a trailing column with no header must still be offered in the mapping UI. */
    @Test
    fun `surfaces a data column that has no header cell`() {
        val res = inspector().inspect("Имя;Телефон\nАнна;+79001112233;важная заметка".toByteArray())
        assertEquals(3, res.columns.size)
        assertEquals("", res.columns[2].header)
        assertEquals(listOf("важная заметка"), res.columns[2].samples)
        assertEquals(null, res.columns[2].autoMapped)
    }

    /**
     * A VISITS file ties a row to a client by PHONE only — there is no name lookup in that path — so
     * offering «Имя»/«Пол»/«Категории» would let the master map columns the write path throws away,
     * and a name-only mapping would pass validation and then skip every single row.
     */
    @Test
    fun `VISITS mode offers only the fields that mode can use`() {
        val csv = "Телефон;Дата визита;Услуга;Сумма\n+79001112233;15.03.2026;Стрижка;2500"
        val res = inspector().inspect(csv.toByteArray(), null, ImportMode.VISITS)

        assertEquals(
            listOf(ImportColumn.PHONE, ImportColumn.VISIT_DATE, ImportColumn.SERVICE, ImportColumn.SPEND),
            res.fields.map { it.value },
        )
        assertEquals(ImportMode.VISITS, res.mode)
        assertTrue(res.mappable)
    }

    @Test
    fun `VISITS mode is not mappable when only a name was recognised`() {
        val res = inspector().inspect("Имя;Комментарий\nАнна;тест".toByteArray(), null, ImportMode.VISITS)
        assertFalse(res.mappable) // a name cannot find a client in this mode
    }

    @Test
    fun `CLIENTS mode does not offer the visit-only service field`() {
        val res = inspector().inspect("Имя;Телефон\nАнна;+79001112233".toByteArray())
        assertTrue(res.fields.none { it.value == ImportColumn.SERVICE })
    }

    @Test
    fun `vCard reports that there is nothing to map`() {
        val vcf = "BEGIN:VCARD\nVERSION:3.0\nFN:Анна\nTEL:+79001234567\nEND:VCARD\n"
        val res = inspector().inspect(vcf.toByteArray())
        assertEquals(ImportSource.VCARD, res.format)
        assertFalse(res.columnMappingSupported)
        assertTrue(res.mappable) // the wizard skips the mapping step, it must not block
    }

    @Test
    fun `exposes the selectable fields so the UI does not hardcode them`() {
        val res = inspector().inspect("Имя;Телефон\nАнна;+79001234567".toByteArray())
        assertEquals(ImportColumn.entries.size - 1, res.fields.size) // SERVICE is visits-only
        assertTrue(res.fields.all { it.label.isNotBlank() })
    }

    @Test
    fun `respects the feature flag`() {
        assertThrows<BusinessRuleException> {
            inspector(enabled = false).inspect("Имя;Телефон\nАнна;+79001234567".toByteArray())
        }
    }
}
