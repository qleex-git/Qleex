package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.common.exception.BusinessRuleException
import org.apache.commons.csv.CSVFormat
import org.apache.poi.openxml4j.util.ZipSecureFile
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.util.IOUtils
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.springframework.stereotype.Component
import java.io.ByteArrayInputStream
import java.io.StringWriter

/**
 * T1.2 — parses an .xlsx (Excel / YCLIENTS / DIKIDI / Арника export) by re-serializing ONE sheet to
 * CSV (via commons-csv's printer, which escapes correctly and — unlike
 * [com.qleex.common.CsvSanitizer] — does NOT formula-neutralize, so values round-trip intact), then
 * delegating to [CsvClientParser]. This reuses ALL of the column mapping, header-row detection,
 * per-row degrade and caps; the only xlsx-specific code is the hardened POI read and sheet choice.
 *
 * Multi-sheet is real, not hypothetical: Арника's published `ШаблонКлиенты.xls` ships `Клиенты` +
 * `Категории`. We pick the sheet whose header row scores best and let the master override it.
 *
 * SECURITY (untrusted ZIP/OOXML): the 10 MB input cap bounds the file; [ZipSecureFile.setMaxEntrySize]
 * + [IOUtils.setByteArrayMaxOverride] cap any single decompressed entry / POI allocation (zip-bomb);
 * POI's default min-inflate-ratio guard stays on; we read cells via [DataFormatter] only and NEVER
 * touch any XML-export path (XXE). Row re-serialization is bounded to the CSV parser's row cap.
 */
@Component
class XlsxClientParser(
    private val csvClientParser: CsvClientParser,
) {

    fun parse(bytes: ByteArray, mapping: ImportMapping? = null): CsvParseResult {
        val sheetIndex = resolveSheetIndex(bytes, mapping)
        val csv = toCsv(bytes, sheetIndex, MAX_SERIALIZED_ROWS)
        return csvClientParser.parse(csv.toByteArray(), mapping)
            .copy(format = ImportSource.XLSX, sheetIndex = sheetIndex)
    }

    /** The first rows of one sheet as a grid, for `/inspect`. Same serialization path as [parse]. */
    fun grid(bytes: ByteArray, sheetIndex: Int, limit: Int = HeaderMatcher.SCAN_ROWS): List<List<String>> =
        csvClientParser.grid(toCsv(bytes, sheetIndex, limit).toByteArray(), limit)

    /** Sheet list for the `/inspect` selector. */
    fun sheets(bytes: ByteArray): List<SheetInfo> = withWorkbook(bytes) { wb ->
        (0 until wb.numberOfSheets).map { i ->
            val sheet = wb.getSheetAt(i)
            SheetInfo(index = i, name = sheet.sheetName, rowCount = sheet.physicalNumberOfRows)
        }
    }

    /**
     * Explicit choice wins (validated against the real sheet count); otherwise the sheet whose best
     * header row matches the most known columns — Арника's `Категории` sheet is a denormalized
     * client×category list and must not beat `Клиенты`.
     */
    fun resolveSheetIndex(bytes: ByteArray, mapping: ImportMapping?): Int {
        val count = withWorkbook(bytes) { it.numberOfSheets }
        if (count == 0) throw BusinessRuleException("В файле нет листов")

        val explicit = mapping?.sheetIndex
        if (explicit != null) {
            if (explicit !in 0 until count) throw BusinessRuleException("В файле нет такого листа")
            return explicit
        }
        return (0 until count).maxByOrNull { i ->
            val g = grid(bytes, i) // one grid per sheet — workbooks here have single-digit sheet counts
            HeaderMatcher.score(g.getOrNull(HeaderMatcher.detectHeaderRow(g)).orEmpty())
        } ?: 0
    }

    private fun toCsv(bytes: ByteArray, sheetIndex: Int, maxRows: Int): String = withWorkbook(bytes) { wb ->
        if (sheetIndex !in 0 until wb.numberOfSheets) throw BusinessRuleException("В файле нет такого листа")
        val sheet = wb.getSheetAt(sheetIndex)
        val colCount = columnCount(sheet)
        val fmt = DataFormatter()
        val out = StringWriter()
        CSVFormat.DEFAULT.print(out).use { printer ->
            var emitted = 0
            for (row in sheet) {
                if (emitted >= maxRows) break
                emitted++
                printer.printRecord((0 until colCount).map { c -> fmt.formatCellValue(row.getCell(c)) })
            }
        }
        out.toString()
    }

    /**
     * Widest row in the header-scan window, not just the first row's width — a 1С dump's title line
     * is one cell wide and would otherwise truncate the table to a single column.
     */
    private fun columnCount(sheet: Sheet): Int {
        var widest = 0
        var scanned = 0
        for (row in sheet) {
            if (scanned >= HeaderMatcher.SCAN_ROWS) break
            scanned++
            widest = maxOf(widest, row.lastCellNum.toInt())
        }
        return widest.coerceIn(1, CsvClientParser.MAX_COLS)
    }

    private fun <T> withWorkbook(bytes: ByteArray, block: (XSSFWorkbook) -> T): T {
        if (bytes.isEmpty()) throw BusinessRuleException("Файл пуст")
        if (bytes.size > CsvClientParser.MAX_FILE_BYTES) {
            throw BusinessRuleException("Файл слишком большой (макс ${CsvClientParser.MAX_FILE_BYTES / 1024 / 1024} МБ)")
        }
        applyPoiHardening()
        return try {
            XSSFWorkbook(ByteArrayInputStream(bytes)).use { wb ->
                if (wb.numberOfSheets == 0) throw BusinessRuleException("В файле нет листов")
                block(wb)
            }
        } catch (e: BusinessRuleException) {
            throw e
        } catch (_: Exception) {
            // Malformed / non-OOXML / encrypted / over-cap entry → friendly error (never a 500).
            throw BusinessRuleException("Не удалось прочитать Excel-файл — проверьте формат или сохраните как CSV")
        }
    }

    /** Global POI/ZipSecureFile caps (idempotent). Import is the only POI user → safe to set process-wide. */
    private fun applyPoiHardening() {
        ZipSecureFile.setMaxEntrySize(MAX_ENTRY_SIZE)
        IOUtils.setByteArrayMaxOverride(MAX_BYTE_ARRAY)
    }

    private companion object {
        // Header may sit below a title block, so allow the scan window on top of the data-row cap.
        const val MAX_SERIALIZED_ROWS = CsvClientParser.MAX_ROWS + HeaderMatcher.SCAN_ROWS + 1
        const val MAX_ENTRY_SIZE = 64L * 1024 * 1024 // a single decompressed zip entry can't exceed 64 MB
        const val MAX_BYTE_ARRAY = 64 * 1024 * 1024 // POI's largest single byte-array allocation
    }
}

/** One sheet of an uploaded workbook, for the `/inspect` sheet selector. */
data class SheetInfo(val index: Int, val name: String, val rowCount: Int)
