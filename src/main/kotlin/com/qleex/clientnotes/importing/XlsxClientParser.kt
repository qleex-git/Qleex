package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.common.exception.BusinessRuleException
import org.apache.commons.csv.CSVFormat
import org.apache.poi.EncryptedDocumentException
import org.apache.poi.openxml4j.util.ZipSecureFile
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.hssf.usermodel.HSSFWorkbook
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
 * PERFORMANCE: every public entry point opens the workbook EXACTLY ONCE. XSSFWorkbook is DOM-based —
 * a 10 MB file expands to hundreds of MB — so re-opening per sheet (as an earlier version did while
 * choosing one) multiplied CPU by the sheet count on an endpoint an unauthenticated-ish caller can
 * hit 60×/hour. Sheet scanning is additionally bounded by [MAX_SHEETS_SCANNED].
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

    fun parse(bytes: ByteArray, mapping: ImportMapping? = null): CsvParseResult = withWorkbook(bytes) { wb ->
        val sheetIndex = chooseSheet(wb, mapping)
        val csv = toCsv(wb.getSheetAt(sheetIndex), MAX_SERIALIZED_ROWS)
        csvClientParser.parse(csv.toByteArray(), mapping)
            .copy(format = formatOf(bytes), sheetIndex = sheetIndex)
    }

    /** Which Excel container this is — the two are indistinguishable downstream but not in the audit. */
    fun formatOf(bytes: ByteArray): ImportSource =
        if (isOle2(bytes)) ImportSource.XLS else ImportSource.XLSX

    /**
     * Everything `/inspect` needs from a workbook, read in ONE pass: the sheet list, which sheet we
     * chose (or the master pinned), and that sheet's first rows as a grid.
     */
    fun shape(bytes: ByteArray, mapping: ImportMapping? = null, limit: Int = HeaderMatcher.SCAN_ROWS): XlsxShape =
        withWorkbook(bytes) { wb ->
            val sheets = (0 until wb.numberOfSheets).map { i ->
                val sheet = wb.getSheetAt(i)
                SheetInfo(index = i, name = sheet.sheetName, rowCount = sheet.physicalNumberOfRows)
            }
            val sheetIndex = chooseSheet(wb, mapping)
            XlsxShape(sheets = sheets, sheetIndex = sheetIndex, grid = gridOf(wb, sheetIndex, limit))
        }

    /**
     * Explicit choice wins (validated against the real sheet count); otherwise the sheet whose best
     * header row matches the most known columns — Арника's `Категории` sheet is a denormalized
     * client×category list and must not beat `Клиенты`.
     */
    private fun chooseSheet(wb: Workbook, mapping: ImportMapping?): Int {
        val count = wb.numberOfSheets
        if (count == 0) throw BusinessRuleException("В файле нет листов")

        val explicit = mapping?.sheetIndex
        if (explicit != null) {
            if (explicit !in 0 until count) throw BusinessRuleException("В файле нет такого листа")
            return explicit
        }
        if (count == 1) return 0
        return (0 until minOf(count, MAX_SHEETS_SCANNED)).maxByOrNull { i ->
            val g = gridOf(wb, i, HeaderMatcher.SCAN_ROWS)
            HeaderMatcher.score(g.getOrNull(HeaderMatcher.detectHeaderRow(g)).orEmpty())
        } ?: 0
    }

    private fun gridOf(wb: Workbook, sheetIndex: Int, limit: Int): List<List<String>> =
        csvClientParser.grid(toCsv(wb.getSheetAt(sheetIndex), limit).toByteArray(), limit)

    private fun toCsv(sheet: Sheet, maxRows: Int): String {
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
        return out.toString()
    }

    /**
     * Widest row in the header-scan window, not just the first row's width — a 1C dump's title line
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

    private fun <T> withWorkbook(bytes: ByteArray, block: (Workbook) -> T): T {
        if (bytes.isEmpty()) throw BusinessRuleException("Файл пуст")
        if (bytes.size > CsvClientParser.MAX_FILE_BYTES) {
            throw BusinessRuleException("Файл слишком большой (макс ${CsvClientParser.MAX_FILE_BYTES / 1024 / 1024} МБ)")
        }
        applyPoiHardening()
        return try {
            openWorkbook(bytes).use { wb ->
                if (wb.numberOfSheets == 0) throw BusinessRuleException("В файле нет листов")
                block(wb)
            }
        } catch (e: BusinessRuleException) {
            throw e
        } catch (_: EncryptedDocumentException) {
            // A password-protected book is not a broken book, and telling the master to "save as CSV"
            // when the real problem is the password sends them in circles.
            throw BusinessRuleException("Файл защищён паролем — снимите пароль в Excel и загрузите снова")
        } catch (_: Exception) {
            // Malformed / non-Excel / over-cap entry → friendly error (never a 500).
            throw BusinessRuleException("Не удалось прочитать Excel-файл — проверьте формат или сохраните как CSV")
        }
    }

    /**
     * Legacy `.xls` (OLE2 compound file) reads through HSSF, modern `.xlsx` (OOXML/ZIP) through XSSF.
     * Both are real inputs here: Арника's ONLY published template is `ШаблонКлиенты.xls`, and 1С's
     * "Сохранить как" still offers the old format. Routing is by MAGIC BYTES, never by filename.
     *
     * HSSF has no ZIP layer, so the zip-bomb caps do not apply to it — its bound is the 10 MB input
     * cap plus POI's byte-array override, and cells are still read through [DataFormatter] only, so
     * neither formulas nor any VBA an old book may carry are ever evaluated.
     */
    private fun openWorkbook(bytes: ByteArray): Workbook =
        if (isOle2(bytes)) HSSFWorkbook(ByteArrayInputStream(bytes)) else XSSFWorkbook(ByteArrayInputStream(bytes))

    /** OLE2 compound-document signature — the `.xls` container. */
    private fun isOle2(bytes: ByteArray): Boolean =
        bytes.size >= OLE2_MAGIC.size && OLE2_MAGIC.indices.all { bytes[it] == OLE2_MAGIC[it] }

    /** Global POI/ZipSecureFile caps (idempotent). Import is the only POI user → safe to set process-wide. */
    private fun applyPoiHardening() {
        ZipSecureFile.setMaxEntrySize(MAX_ENTRY_SIZE)
        IOUtils.setByteArrayMaxOverride(MAX_BYTE_ARRAY)
    }

    private companion object {
        // Header may sit below a title block, so allow the scan window on top of the data-row cap.
        const val MAX_SERIALIZED_ROWS = CsvClientParser.MAX_ROWS + HeaderMatcher.SCAN_ROWS + 1
        // Auto-selection only looks at the first sheets; a hostile 200-sheet workbook must not turn
        // one request into 200 grid builds. The master can still pick any sheet explicitly.
        const val MAX_SHEETS_SCANNED = 8
        const val MAX_ENTRY_SIZE = 64L * 1024 * 1024 // a single decompressed zip entry can't exceed 64 MB
        const val MAX_BYTE_ARRAY = 64 * 1024 * 1024 // POI's largest single byte-array allocation
        val OLE2_MAGIC = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
        )
    }
}

/** One sheet of an uploaded workbook, for the `/inspect` sheet selector. */
data class SheetInfo(val index: Int, val name: String, val rowCount: Int)

/** One-pass read of a workbook: its sheets, the chosen sheet, and that sheet's first rows. */
data class XlsxShape(
    val sheets: List<SheetInfo>,
    val sheetIndex: Int,
    val grid: List<List<String>>,
)
