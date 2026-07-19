package com.qleex.clientnotes.importing.dto

import com.qleex.clientnotes.importing.enums.ImportMode

/**
 * What the import is allowed to WRITE — distinct from [ImportMapping], which only says how to READ
 * the file. Sent with `/commit`; the fields below carry the conservative defaults the wizard
 * starts from.
 *
 * Kotlin default values apply on deserialization (see JacksonConfig), so a partial payload keeps
 * the conservative defaults below rather than failing.
 */
data class ImportOptions(
    /** What the file is — one row per client, or one row per visit. See [ImportMode]. */
    val mode: ImportMode = ImportMode.CLIENTS,

    /**
     * Create the tags found in the file. OFF by default and surfaced as an explicit checkbox with the
     * list of names: a mis-mapped free-text column would otherwise fill the master's tag list with
     * garbage they then delete one by one.
     */
    val createTags: Boolean = false,

    /**
     * Enrich clients this master already has (the LINK_EXISTING rows) instead of only counting them.
     * ON by default: importing a phone book and then a YCLIENTS export is the normal path, and the
     * second file is expected to fill in the emails the first one lacked.
     */
    val updateExisting: Boolean = true,

    /**
     * Let file values replace data the master already has. OFF by default, because the file is
     * almost always OLDER than what the master typed into Qleex — silently overwriting a note they
     * wrote yesterday with a stale comment from their previous CRM is the worst outcome here.
     * With this off, [updateExisting] fills only fields that are still empty.
     */
    val overwriteExisting: Boolean = false,

    /**
     * Row numbers the master unticked in the preview — they are NOT imported.
     *
     * This exists because a phone book is not a client base: it also holds the master's family,
     * their dentist and a taxi dispatcher. YCLIENTS and Altegio solve the same problem with
     * per-contact checkboxes, and Apple's review guidelines (5.1.1) push apps toward a picker rather
     * than wholesale access. Enforced HERE, not only in the UI, so the excluded rows cannot be
     * imported by a crafted request either.
     */
    val excludedRows: Set<Int> = emptySet(),
) {
    fun isExcluded(rowNumber: Int): Boolean = rowNumber in excludedRows

    companion object {
        val DEFAULT = ImportOptions()
    }
}
