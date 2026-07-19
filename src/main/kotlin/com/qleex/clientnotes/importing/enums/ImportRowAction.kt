package com.qleex.clientnotes.importing.enums

/**
 * What the importer proposes to do with one parsed row (shown in the dry-run preview; editable by the
 * master before commit).
 */
enum class ImportRowAction {
    /** A new client (name-only STUB, or promotable when a phone is present). */
    CREATE,

    /** The phone already belongs to one of this master's clients → attach to it instead of duplicating. */
    LINK_EXISTING,

    /** Not importable (no name and no usable phone). */
    SKIP,

    /** The same phone appeared earlier in this file → fold into the first occurrence. */
    DUPLICATE_IN_FILE,

    /** VISITS mode: a new visit will be attached to an existing client. */
    VISIT_ADD,

    /** VISITS mode: this exact visit (client + date + service) is already recorded → re-import safe. */
    VISIT_DUPLICATE,
}
