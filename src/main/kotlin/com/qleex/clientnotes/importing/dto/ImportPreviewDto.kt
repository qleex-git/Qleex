package com.qleex.clientnotes.importing.dto

import com.qleex.clientnotes.importing.enums.ImportMode
import com.qleex.clientnotes.importing.enums.ImportRowAction
import java.util.UUID

/** One row of the dry-run import preview. */
data class ImportPreviewRowDto(
    val rowNumber: Int,
    val name: String?,
    val phone: String?, // raw, as it appeared in the file
    val email: String?,
    val action: ImportRowAction,
    val existingClientId: UUID?, // set when action == LINK_EXISTING
    val degraded: Boolean,
    val issues: List<String>,
    /** Fuzzy match: an existing client this row looks like. A hint only — never auto-linked. */
    val similarClientId: UUID? = null,
    val similarClientName: String? = null,
)

/**
 * Dry-run report for an uploaded client file — what WOULD happen on commit. No data is written.
 * [truncated] = the file had more than the parser's row cap; only the first rows are shown.
 */
data class ImportPreviewDto(
    val totalRows: Int,
    val truncated: Boolean,
    val mappedColumns: Set<String>,
    val toCreate: Int,
    val toLink: Int,
    val toSkip: Int,
    val degraded: Int,
    val rows: List<ImportPreviewRowDto>,
    /** Which sheet / header row the preview actually used — echoed so the UI can show and correct it. */
    val sheetIndex: Int = 0,
    val headerRow: Int = 0,
    /**
     * Category/tag names found in the file that this master does not have yet. Shown with an opt-in
     * checkbox: creating them silently would let a mis-mapped free-text column bury the master's tag
     * list in garbage.
     */
    val newTags: List<String> = emptyList(),
    /**
     * File-level problems the master should see BEFORE committing — e.g. the import would exceed the
     * per-master cap on clients without a phone. The commit is one transaction that aborts as a
     * whole, so a limit discovered at write time costs the master the entire run; warning here is
     * the difference between "fix your file" and "you lost 20 minutes".
     */
    val warnings: List<String> = emptyList(),
    /** Echoes the mode the preview was computed for, so the UI can label the counters correctly. */
    val mode: ImportMode = ImportMode.CLIENTS,
)
