package com.qleex.clientnotes.importing.dto

import java.util.UUID

/**
 * Result of reverting an import batch. [deleted] = import-created clients removed (those untouched
 * since the import); [skipped] = clients kept because they have post-import activity (a booking, a
 * note, a manual visit, a real verified login, …) or were merged away — deleting them would destroy
 * real data, so revert leaves them. [alreadyReverted] = the batch was already reverted (idempotent).
 */
data class ImportRevertResultDto(
    val batchId: UUID,
    val deleted: Int,
    val skipped: Int,
    val alreadyReverted: Boolean,
    /**
     * Imported visits removed. Kept SEPARATE from [deleted] (clients): summing them would report
     * "удалено 14" for an import that removed 2 clients, and a VISITS batch deletes no clients at all.
     */
    val visitsDeleted: Int = 0,
)
