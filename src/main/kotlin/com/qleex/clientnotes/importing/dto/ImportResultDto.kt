package com.qleex.clientnotes.importing.dto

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
)
