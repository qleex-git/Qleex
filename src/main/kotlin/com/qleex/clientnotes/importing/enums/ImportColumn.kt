package com.qleex.clientnotes.importing.enums

/**
 * A canonical import field. The file's own columns are mapped onto these — automatically by header
 * text ([com.qleex.clientnotes.importing.HeaderMatcher]) and, when that fails or guesses wrong, by an
 * explicit per-column mapping the master picks in the UI.
 *
 * Kept deliberately small: no vendor in this market publishes the column layout of its EXPORT (only
 * of its import template), so the alias dictionary can never be complete — the manual mapping is the
 * real contract, and this enum is its vocabulary.
 */
enum class ImportColumn(val label: String) {
    NAME("Имя"),
    PHONE("Телефон"),
    EMAIL("Email"),
    BIRTHDAY("Дата рождения"),
    NOTE("Комментарий"),
    VISIT_DATE("Дата последнего визита"),
    SPEND("Сумма"),
    VISITS("Количество визитов"),
    ;

    companion object {
        /** Without at least one of these a row can't identify a client, so a file without them is rejected. */
        val IDENTIFYING = setOf(NAME, PHONE)
    }
}
