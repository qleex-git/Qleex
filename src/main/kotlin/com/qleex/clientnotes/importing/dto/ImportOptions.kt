package com.qleex.clientnotes.importing.dto

/**
 * What the import is allowed to WRITE — distinct from [ImportMapping], which only says how to READ
 * the file. Sent with `/commit`; the accessors below carry the conservative defaults the wizard
 * starts from.
 *
 * Every field is nullable ON PURPOSE. Boot 4 runs Jackson 3 (tools.jackson) while this project only
 * has the Jackson-2 Kotlin module on the classpath, so Kotlin default parameter values are NOT
 * applied during deserialization: a field the caller omits arrives as `null`, and a non-null
 * `Boolean` would blow up instead of defaulting. Read the `*Enabled` accessors, never the raw
 * fields.
 */
data class ImportOptions(
    private val createTags: Boolean? = null,
    private val updateExisting: Boolean? = null,
    private val overwriteExisting: Boolean? = null,
) {
    /**
     * Create the tags found in the file. OFF by default and surfaced as an explicit checkbox with the
     * list of names: a mis-mapped free-text column would otherwise fill the master's tag list with
     * garbage they then delete one by one.
     */
    val createTagsEnabled: Boolean get() = createTags == true

    /**
     * Enrich clients this master already has (the LINK_EXISTING rows) instead of only counting them.
     * ON by default: importing a phone book and then a YCLIENTS export is the normal path, and the
     * second file is expected to fill in the emails the first one lacked.
     */
    val updateExistingEnabled: Boolean get() = updateExisting != false

    /**
     * Let file values replace data the master already has. OFF by default, because the file is
     * almost always OLDER than what the master typed into Qleex — silently overwriting a note they
     * wrote yesterday with a stale comment from their previous CRM is the worst outcome here.
     * With this off, [updateExistingEnabled] fills only fields that are still empty.
     */
    val overwriteExistingEnabled: Boolean get() = overwriteExisting == true

    companion object {
        val DEFAULT = ImportOptions()
    }
}
