package com.qleex.clientnotes.importing.dto

import com.qleex.clientnotes.importing.enums.ImportColumn

/**
 * An explicit, master-chosen reading of the uploaded file — the override for everything the parser
 * would otherwise guess. Sent (as JSON) with `/preview` and `/commit` after the master reviews the
 * `/inspect` result; `null` anywhere means "keep the automatic guess for this part".
 *
 * [columns] is keyed by the file's own 0-based column index, so it survives duplicate and blank
 * header cells — which real exports do contain.
 */
data class ImportMapping(
    /** 0-based sheet index (xlsx only; ignored for CSV/vCard). */
    val sheetIndex: Int? = null,
    /** 0-based index of the header row WITHIN the sheet — 1С dumps put a title line above it. */
    val headerRow: Int? = null,
    /** File column index → canonical field. An index left out is simply not imported. */
    val columns: Map<Int, ImportColumn>? = null,
) {
    /** True when the master actually pinned columns (an empty map means "import nothing" and is invalid). */
    val hasColumns: Boolean get() = !columns.isNullOrEmpty()

    companion object {
        /** Guard against a hostile/absurd payload — real files are far below these. */
        const val MAX_SHEET_INDEX = 64
        const val MAX_HEADER_ROW = 200
    }
}
