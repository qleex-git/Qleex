package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportFieldDto
import com.qleex.clientnotes.importing.dto.ImportInspectDto
import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.dto.InspectColumnDto
import com.qleex.clientnotes.importing.dto.InspectSheetDto
import com.qleex.clientnotes.importing.enums.ImportColumn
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

    fun inspect(bytes: ByteArray, mapping: ImportMapping? = null): ImportInspectDto {
        if (!importProperties.enabled) throw BusinessRuleException("Импорт клиентов отключён")

        val format = clientFileParser.detectFormat(bytes)
        if (format == ImportSource.VCARD) return vCardShape()

        val sheets = if (format == ImportSource.XLSX) {
            xlsxClientParser.sheets(bytes).map { InspectSheetDto(it.index, it.name, it.rowCount) }
        } else {
            emptyList()
        }
        val sheetIndex = if (format == ImportSource.XLSX) xlsxClientParser.resolveSheetIndex(bytes, mapping) else 0

        val grid = when (format) {
            ImportSource.XLSX -> xlsxClientParser.grid(bytes, sheetIndex)
            else -> csvClientParser.grid(bytes)
        }
        if (grid.isEmpty()) throw BusinessRuleException("Файл пуст")

        val headerRow = mapping?.headerRow?.takeIf { it in grid.indices } ?: HeaderMatcher.detectHeaderRow(grid)
        val headers = grid.getOrNull(headerRow).orEmpty()
        val dataRows = grid.drop(headerRow + 1)

        val columns = headers.mapIndexed { idx, header ->
            InspectColumnDto(
                index = idx,
                header = header,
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
            fields = ImportColumn.entries.map { ImportFieldDto(it, it.label) },
            mappable = ImportColumn.IDENTIFYING.any { it in autoMapping.values },
            columnMappingSupported = true,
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
        fields = ImportColumn.entries.map { ImportFieldDto(it, it.label) },
        mappable = true,
        columnMappingSupported = false,
    )

    private companion object {
        const val SAMPLES_PER_COLUMN = 3
    }
}
