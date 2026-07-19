package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.enums.ImportColumn

/**
 * Header-text → [ImportColumn] dictionary, plus the header-ROW detection built on top of it.
 *
 * Why row detection exists: a 1С:Салон красоты «Вывести список…» dump puts the report's title above
 * the table, so the header is NOT the first row; Арника ships a two-sheet workbook. Rather than
 * assume row 0, we score the first [SCAN_ROWS] rows by how many cells look like known headers and
 * take the best — and we surface the runner-ups so the master can override the guess.
 *
 * This is best-effort by construction: no RU vendor documents its export layout, so a miss is normal
 * and must degrade into "pick the columns yourself", never into a rejected file.
 */
object HeaderMatcher {

    const val SCAN_ROWS = 20

    /** Case- and punctuation-insensitive lookup of one header cell. */
    fun match(header: String?): ImportColumn? =
        header?.let { ALIASES[normalize(it)] }

    fun normalize(h: String): String =
        h.lowercase().replace(PUNCT, " ").replace(WS, " ").trim()

    /** How many cells of [row] look like known headers — the header-row score. */
    fun score(row: List<String>): Int =
        row.mapNotNull { match(it) }.distinct().size

    /**
     * Best header-row index within [grid], or 0 when nothing scores. A row only qualifies if at least
     * one data row follows it — otherwise a trailing legend line could win over the real header.
     */
    fun detectHeaderRow(grid: List<List<String>>): Int {
        var bestIdx = 0
        var bestScore = 0
        grid.take(SCAN_ROWS).forEachIndexed { idx, row ->
            val s = score(row)
            // Strictly-greater keeps the FIRST of equally-good rows (the real header precedes any
            // repeated header inside the data).
            if (s > bestScore && hasDataBelow(grid, idx)) {
                bestScore = s
                bestIdx = idx
            }
        }
        return bestIdx
    }

    /** Plausible header rows, best first (score > 0), capped — feeds the "строка заголовка" selector. */
    fun headerRowCandidates(grid: List<List<String>>): List<Int> =
        grid.asSequence()
            .take(SCAN_ROWS)
            .mapIndexed { idx, row -> idx to score(row) }
            .filter { (idx, s) -> s > 0 && hasDataBelow(grid, idx) }
            .sortedWith(compareByDescending<Pair<Int, Int>> { it.second }.thenBy { it.first })
            .map { it.first }
            .take(MAX_CANDIDATES)
            .toList()

    private fun hasDataBelow(grid: List<List<String>>, idx: Int): Boolean =
        grid.drop(idx + 1).any { row -> row.any { it.isNotBlank() } }

    private val PUNCT = Regex("[._:\\-]+")
    private val WS = Regex("\\s+")
    private const val MAX_CANDIDATES = 5

    /**
     * RU + EN header aliases. Sources: YCLIENTS / Altegio import docs, Арника's published
     * `ШаблонКлиенты.xls`, Google Contacts CSV (both header generations), and our OWN export's header
     * line (round-trip — see CsvClientParserTest).
     */
    private val ALIASES: Map<String, ImportColumn> = buildMap {
        listOf(
            "имя", "name", "клиент", "client", "фио", "ф и о", "имя клиента", "contact", "контакт",
            "full name", "customer", "имя и фамилия", "клиент имя", "first name", "given name",
            "наименование",
        ).forEach { put(it, ImportColumn.NAME) }

        listOf(
            "телефон", "phone", "тел", "номер", "mobile", "phone number", "номер телефона",
            "тел номер", "mobile phone", "сотовый", "телефон клиента", "phone 1 value",
            "phone 1 значение", "мобильный", "мобильный телефон",
            // "Моб. телефон" normalises to "моб телефон" (the dot becomes a space, not nothing).
            "моб телефон", "моб тел", "телефон 1", "phone 1", "контактный телефон",
        ).forEach { put(it, ImportColumn.PHONE) }

        listOf(
            "email", "e mail", "почта", "эл почта", "mail", "электронная почта", "e mail 1 value",
            "email 1 value", "e mail address",
        ).forEach { put(it, ImportColumn.EMAIL) }

        listOf(
            "др", "дата рождения", "birthday", "birth date", "др клиента", "день рождения",
            "birthdate", "dob", "date of birth",
        ).forEach { put(it, ImportColumn.BIRTHDAY) }

        listOf(
            "заметка", "note", "комментарий", "comment", "notes", "примечание", "о клиенте",
            "заметки", "comments",
        ).forEach { put(it, ImportColumn.NOTE) }

        listOf(
            "последний визит", "дата визита", "дата последнего визита", "last visit", "visit date",
            "последнее посещение", "last visit date",
        ).forEach { put(it, ImportColumn.VISIT_DATE) }

        // "потратил"/"оплатил" are the literal YCLIENTS headers; "сумма продаж"/"баланс" are Арника's.
        listOf(
            "сумма", "потрачено", "потратил", "оплатил", "всего потрачено", "оборот", "spent",
            "total spent", "total paid", "paid", "total", "выручка", "сумма визитов", "сумма продаж",
            "баланс", "потрачено всего",
        ).forEach { put(it, ImportColumn.SPEND) }

        listOf(
            "визитов", "посещений", "кол во визитов", "количество визитов", "visits", "visit count",
            "число визитов", "визиты",
        ).forEach { put(it, ImportColumn.VISITS) }
    }
}
