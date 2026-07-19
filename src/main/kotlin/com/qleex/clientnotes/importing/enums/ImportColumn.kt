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
    // Арника's `ШаблонКлиенты.xls` and YCLIENTS-with-ФИО-enabled split the name across three
    // columns; 1С and phone books keep it in one. Both shapes must survive.
    LAST_NAME("Фамилия"),
    MIDDLE_NAME("Отчество"),
    PHONE("Телефон"),
    PHONE_EXTRA("Дополнительный телефон"),
    EMAIL("Email"),
    BIRTHDAY("Дата рождения"),
    GENDER("Пол"),
    DISCOUNT("Скидка"),
    CARD("№ карты"),
    TAGS("Категории"),
    NOTE("Комментарий"),
    VISIT_DATE("Дата последнего визита"),
    /** Per-visit history only: what was done at that visit. Ignored when importing clients. */
    SERVICE("Услуга"),
    SPEND("Сумма"),
    VISITS("Количество визитов"),
    ;

    companion object {
        /**
         * Without at least one of these a row can't identify a client, so a file without them is
         * rejected. A surname alone counts: an Арника export splits ФИО, and a row that has only
         * «Смирнова» is still a person the master can recognise.
         */
        val IDENTIFYING = setOf(NAME, LAST_NAME, PHONE)

        /** The columns that compose the single stored client name, in official RU order. */
        val NAME_PARTS = listOf(LAST_NAME, NAME, MIDDLE_NAME)
    }
}
