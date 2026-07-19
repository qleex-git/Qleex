package com.qleex.clientnotes.importing.dto

import com.qleex.clientnotes.importing.enums.ImportMode
import java.util.UUID

/**
 * Result of committing a client-base import. [batchId] identifies the import_batch (for a later
 * one-shot revert). The counts reconcile to the parsed-row total: every row is created, linked, or
 * skipped (existing-global / duplicate-in-file / empty).
 */
data class ImportResultDto(
    val batchId: UUID,
    val created: Int, // new clients created (name-only stubs + brand-new phone clients)
    val linked: Int, // rows whose phone is already this master's client (no-op)
    val skippedExistingAccount: Int, // phone belongs to an existing Qleex account NOT this master's client → not adopted
    val skippedDuplicateInFile: Int, // the same phone appeared earlier in the file
    val skippedEmpty: Int, // no usable identifier (no name and no valid phone)
    // Phase 2 — what the import did BEYOND creating rows.
    val updated: Int = 0, // existing clients whose card gained data from the file
    val tagsCreated: Int = 0, // new master tags minted from the file's category column
    val tagsAssigned: Int = 0,
    /** Tag names the per-master cap refused to create — the master saw them in the preview. */
    val tagsSkippedByCap: List<String> = emptyList(),
    // Phase 3 — VISITS mode.
    val visitsCreated: Int = 0,
    /**
     * Aggregate «Импортированная история» rows replaced by the detailed visits in this import.
     * Reported so the numbers in the CRM changing is explainable rather than mysterious.
     */
    val aggregatesReplaced: Int = 0,
    val mode: ImportMode = ImportMode.CLIENTS,
    /** Rows the master unticked in the preview — deliberately not imported. */
    val excluded: Int = 0,
)
