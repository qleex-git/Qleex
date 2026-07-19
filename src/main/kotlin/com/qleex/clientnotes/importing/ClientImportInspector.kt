package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportFieldDto
import com.qleex.clientnotes.importing.dto.ImportInspectDto
import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.dto.InspectColumnDto
import com.qleex.clientnotes.importing.dto.InspectSheetDto
import com.qleex.clientnotes.importing.enums.ImportColumn
import com.qleex.clientnotes.importing.enums.ImportMode
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.common.exception.BusinessRuleException
import org.springframework.stereotype.Service

/**
 * Phase 1 of the wizard — read the file's SHAPE without importing anything, so the master can confirm
 * or correct how we read it (which sheet, which row is the header, what each column means).
 *
 * This exists because the automatic guess cannot be made reliable: no Russian beauty CRM documents
 * the column layout of its EXPORT (only of its import template), so an unrecognised header is the
 * normal case, not the exceptional one. Both market leaders (DIKIDI, YCLIENTS) ship exactly this
 * screen, so it is also the interaction masters already know.
 *
 * Writes nothing and touches no client data — it only reads the uploaded bytes, which are never stored.
 */
@Service
class ClientImportInspector(
    private val clientFileParser: ClientFileParser,
    private val csvClientParser: CsvClientParser,
    private val xlsxClientParser: XlsxClientParser,
    private val importProperties: ImportProperties,
) {

    fun inspect(
        bytes: ByteArray,
        mapping: ImportMapping? = null,
        mode: ImportMode = ImportMode.CLIENTS,
    ): ImportInspectDto {
        if (!importProperties.enabled) throw BusinessRuleException("Импорт клиентов отключён")

        val format = clientFileParser.detectFormat(bytes)
        if (format == ImportSource.VCARD) return vCardShape()

        // Read far enough to SHOW the pinned header row and some data under it, not just the
        // auto-detection window — otherwise pinning a row below row 20 would inspect fine and then
        // fail on preview.
        val limit = maxOf(HeaderMatcher.SCAN_ROWS, (mapping?.headerRow ?: 0) + 1 + SAMPLES_PER_COLUMN)

        // One workbook open for the whole inspect (sheets + chosen sheet + its grid) — XSSFWorkbook is
        // DOM-based, so re-opening per question would multiply CPU by the sheet count.
        val xlsx = if (format == ImportSource.XLSX) xlsxClientParser.shape(bytes, mapping, limit) else null
        val sheets = xlsx?.sheets.orEmpty().map { InspectSheetDto(it.index, it.name, it.rowCount) }
        val sheetIndex = xlsx?.sheetIndex ?: 0
        val grid = xlsx?.grid ?: csvClientParser.grid(bytes, limit)
        if (grid.isEmpty()) throw BusinessRuleException("Файл пуст")

        // Same verdict as the parser for the same input: a pinned row that isn't there is an error
        // here too. Silently inspecting a DIFFERENT row than requested would hand the wizard a
        // mapping that then 409s on preview.
        val headerRow = mapping?.headerRow ?: HeaderMatcher.detectHeaderRow(grid)
        if (headerRow !in grid.indices) {
            throw BusinessRuleException("В файле нет строки ${headerRow + 1} — выберите другую строку заголовка")
        }
        val headers = grid.getOrNull(headerRow).orEmpty()
        val dataRows = grid.drop(headerRow + 1)

        // Width comes from the WIDEST row, not from the header row: a column whose header cell is
        // missing (a trailing unnamed column — common in RU exports) still holds data, and deriving
        // the list from the header alone made it invisible in the mapping UI, so it could never be
        // imported at all.
        val width = maxOf(headers.size, dataRows.maxOfOrNull { it.size } ?: 0).coerceAtMost(CsvClientParser.MAX_COLS)

        val columns = (0 until width).map { idx ->
            InspectColumnDto(
                index = idx,
                header = headers.getOrNull(idx).orEmpty(),
                samples = dataRows.asSequence()
                    .mapNotNull { it.getOrNull(idx)?.takeIf(String::isNotBlank) }
                    .take(SAMPLES_PER_COLUMN)
                    .toList(),
                autoMapped = null, // filled below — first match per field wins, mirroring the parser
            )
        }

        // Mirror CsvClientParser.resolveColumns: first column matching a field wins, so the UI's
        // pre-filled state is EXACTLY what an unmapped preview would do.
        val autoMapping = LinkedHashMap<Int, ImportColumn>()
        val claimed = HashSet<ImportColumn>()
        headers.forEachIndexed { idx, header ->
            val col = HeaderMatcher.match(header) ?: return@forEachIndexed
            if (claimed.add(col)) autoMapping[idx] = col
        }

        return ImportInspectDto(
            format = format,
            sheets = sheets,
            sheetIndex = sheetIndex,
            headerRow = headerRow,
            headerRowCandidates = HeaderMatcher.headerRowCandidates(grid),
            columns = columns.map { it.copy(autoMapped = autoMapping[it.index]) },
            autoMapping = autoMapping,
            fields = fieldsFor(mode),
            // In VISITS mode a row is tied to a client by PHONE only — there is no name lookup — so a
            // name-only mapping would map cleanly and then skip every single row.
            mappable = identifyingFor(mode).any { it in autoMapping.values },
            columnMappingSupported = true,
            mode = mode,
        )
    }

    /** vCard has fixed semantics (FN / TEL / EMAIL) — nothing to map, so the wizard skips this step. */
    private fun vCardShape() = ImportInspectDto(
        format = ImportSource.VCARD,
        sheets = emptyList(),
        sheetIndex = 0,
        headerRow = 0,
        headerRowCandidates = emptyList(),
        columns = emptyList(),
        autoMapping = emptyMap(),
        fields = fieldsFor(ImportMode.CLIENTS),
        mappable = true,
        columnMappingSupported = false,
    )

    /**
     * Only the fields the chosen mode can actually USE. Offering «Пол» or «Категории» for a visit
     * history would let the master map columns the VISITS write path throws away without a word.
     */
    private fun fieldsFor(mode: ImportMode): List<ImportFieldDto> =
        columnsFor(mode).map { ImportFieldDto(it, it.label) }

    private fun columnsFor(mode: ImportMode): List<ImportColumn> = when (mode) {
        ImportMode.VISITS -> listOf(
            ImportColumn.PHONE, ImportColumn.VISIT_DATE, ImportColumn.SERVICE, ImportColumn.SPEND,
        )
        ImportMode.CLIENTS -> ImportColumn.entries.filter { it != ImportColumn.SERVICE }
    }

    private fun identifyingFor(mode: ImportMode): Set<ImportColumn> = when (mode) {
        ImportMode.VISITS -> setOf(ImportColumn.PHONE)
        ImportMode.CLIENTS -> ImportColumn.IDENTIFYING
    }

    private companion object {
        const val SAMPLES_PER_COLUMN = 3
    }
}
