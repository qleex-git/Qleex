package com.qleex.clientnotes.importing.enums

/**
 * What the uploaded file IS. Chosen by the master, never guessed: the two shapes are ambiguous — a
 * client export with two rows for the same phone looks exactly like a two-visit history — and
 * guessing wrong either duplicates clients or silently drops their history.
 *
 * The wizard still HINTS when a file looks like history (repeated phones + a date column), so the
 * master is nudged rather than left to discover the mode on their own.
 */
enum class ImportMode {
    /** One row per client. Creates/links clients; visit columns fold into one aggregate record. */
    CLIENTS,

    /**
     * One row per VISIT. Creates no clients — it attaches history to clients that already exist, so
     * it is the second step after a CLIENTS import. Rows whose client can't be found are reported,
     * not invented.
     */
    VISITS,
}
