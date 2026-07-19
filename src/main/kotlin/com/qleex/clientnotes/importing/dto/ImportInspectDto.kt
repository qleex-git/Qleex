package com.qleex.clientnotes.importing.dto

import com.qleex.clientnotes.importing.enums.ImportColumn
import com.qleex.clientnotes.importing.enums.ImportMode
import com.qleex.clientnotes.importing.enums.ImportSource

/** One sheet of an uploaded workbook (xlsx only). */
data class InspectSheetDto(
    val index: Int,
    val name: String,
    val rowCount: Int,
)

/** One column of the chosen sheet: its header text, a few real values, and our guess for it. */
data class InspectColumnDto(
    val index: Int,
    val header: String,
    /** First non-blank values below the header — the master maps by looking at DATA, not header text. */
    val samples: List<String>,
    val autoMapped: ImportColumn?,
)

/** One selectable target field, so the UI doesn't hardcode the enum's labels. */
data class ImportFieldDto(
    val value: ImportColumn,
    val label: String,
)

/**
 * The `/inspect` result — everything the mapping UI needs: which sheet and header row we chose, what
 * else it could have been, what each column looks like, and our automatic guess (pre-filled, always
 * overridable).
 *
 * [mappable] is false when the guess found neither name nor phone — the UI must then REQUIRE a manual
 * mapping instead of letting the master hit a dead-end 400 on preview.
 */
data class ImportInspectDto(
    val format: ImportSource,
    val sheets: List<InspectSheetDto>,
    val sheetIndex: Int,
    val headerRow: Int,
    val headerRowCandidates: List<Int>,
    val columns: List<InspectColumnDto>,
    val autoMapping: Map<Int, ImportColumn>,
    val fields: List<ImportFieldDto>,
    val mappable: Boolean,
    /** vCard carries no columns — the wizard skips straight to preview. */
    val columnMappingSupported: Boolean,
    /** Echoes the mode this shape was read for; [fields] is filtered to what that mode can use. */
    val mode: ImportMode = ImportMode.CLIENTS,
)
