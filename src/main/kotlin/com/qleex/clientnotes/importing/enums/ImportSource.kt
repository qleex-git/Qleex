package com.qleex.clientnotes.importing.enums

/**
 * Origin of an imported visit / batch (T1.2). Stored as TEXT + CHECK (see V46, widened by V77). MANUAL is a single
 * master-entered past visit (no file, no batch); the rest are file/contacts imports grouped by a batch.
 */
enum class ImportSource {
    CSV,
    XLSX,
    XLS,
    VCARD,
    GOOGLE_CONTACTS,
    MANUAL,
}
