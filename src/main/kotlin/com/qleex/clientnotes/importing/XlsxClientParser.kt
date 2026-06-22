package com.qleex.clientnotes.importing

import com.qleex.common.exception.BusinessRuleException
import org.apache.commons.csv.CSVFormat
import org.apache.poi.openxml4j.util.ZipSecureFile
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.util.IOUtils
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.springframework.stereotype.Component
import java.io.ByteArrayInputStream
import java.io.StringWriter

/**
 * T1.2 — parses an .xlsx (Excel / YCLIENTS / DIKIDI export) by reading the FIRST sheet with POI and
 * re-serializing the cells to CSV (via commons-csv's printer, which escapes correctly and — unlike
 * [com.qleex.common.CsvSanitizer] — does NOT formula-neutralize, so values round-trip intact), then
 * delegating to [CsvClientParser]. This reuses ALL of the column-alias mapping, per-row degrade and
 * caps; the only xlsx-specific code is the hardened POI read.
 *
 * SECURITY (untrusted ZIP/OOXML): the 5 MB input cap bounds the file; [ZipSecureFile.setMaxEntrySize]
 * + [IOUtils.setByteArrayMaxOverride] cap any single decompressed entry / POI allocation (zip-bomb);
 * POI's default min-inflate-ratio guard stays on; we read cells via [DataFormatter] only and NEVER
 * touch any XML-export path (XXE). Row re-serialization is bounded to the CSV parser's row cap.
 */
@Component
class XlsxClientParser(
    private val csvClientParser: CsvClientParser,
) {

    fun parse(bytes: ByteArray): CsvParseResult {
        if (bytes.isEmpty()) throw BusinessRuleException("Файл пуст")
        if (bytes.size > CsvClientParser.MAX_FILE_BYTES) {
            throw BusinessRuleException("Файл слишком большой (макс ${CsvClientParser.MAX_FILE_BYTES / 1024 / 1024} МБ)")
        }
        applyPoiHardening()

        val csv = StringWriter()
        try {
            XSSFWorkbook(ByteArrayInputStream(bytes)).use { wb ->
                if (wb.numberOfSheets == 0) throw BusinessRuleException("В файле нет листов")
                val sheet = wb.getSheetAt(0)
                val header = sheet.getRow(sheet.firstRowNum) ?: throw BusinessRuleException("Пустой лист")
                val colCount = header.lastCellNum.toInt().coerceIn(1, MAX_COLS)
                val fmt = DataFormatter()
                CSVFormat.DEFAULT.print(csv).use { printer ->
                    var emitted = 0
                    for (row in sheet) {
                        if (emitted >= CsvClientParser.MAX_ROWS + 1) break // header + the CSV parser's row cap
                        emitted++
                        printer.printRecord((0 until colCount).map { c -> fmt.formatCellValue(row.getCell(c)) })
                    }
                }
            }
        } catch (e: BusinessRuleException) {
            throw e
        } catch (_: Exception) {
            // Malformed / non-OOXML / encrypted / over-cap entry → friendly error (never a 500).
            throw BusinessRuleException("Не удалось прочитать Excel-файл — проверьте формат или сохраните как CSV")
        }

        return csvClientParser.parse(csv.toString().toByteArray()).copy(format = com.qleex.clientnotes.importing.enums.ImportSource.XLSX)
    }

    /** Global POI/ZipSecureFile caps (idempotent). Import is the only POI user → safe to set process-wide. */
    private fun applyPoiHardening() {
        ZipSecureFile.setMaxEntrySize(MAX_ENTRY_SIZE)
        IOUtils.setByteArrayMaxOverride(MAX_BYTE_ARRAY)
    }

    private companion object {
        const val MAX_COLS = 64
        const val MAX_ENTRY_SIZE = 64L * 1024 * 1024 // a single decompressed zip entry can't exceed 64 MB
        const val MAX_BYTE_ARRAY = 64 * 1024 * 1024 // POI's largest single byte-array allocation
    }
}
