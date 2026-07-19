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

    /**
     * Case- and punctuation-insensitive lookup of one header cell, with a fallback for Google
     * Contacts' repeated `Phone 1 - Value` / `E-mail 2 - Value` pairs (a contact with three phones
     * exports six columns). Only the FIRST such pair is worth mapping automatically — the caller
     * keeps the first match per field — and the `- Label` halves carry no client data at all.
     */
    fun match(header: String?): ImportColumn? {
        val h = header?.let { normalize(it) }?.takeIf { it.isNotEmpty() } ?: return null
        ALIASES[h]?.let { return it }
        GOOGLE_PAIR.matchEntire(h)?.let { m ->
            // "label" halves are the TYPE of the value ("Mobile", "Home") — never the value itself.
            if (m.groupValues[3] != "value") return null
            return if (m.groupValues[1].startsWith("phone")) ImportColumn.PHONE else ImportColumn.EMAIL
        }
        return null
    }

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

    // Normalisation has already turned "E-mail 1 - Value" into "e mail 1 value".
    private val GOOGLE_PAIR = Regex("^(phone|e ?mail|email) (\\d+) (value|label)$")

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

        // Phase 3 — per-visit history files carry the performed service per row.
        listOf(
            "услуга", "услуги", "service", "наименование услуги", "работа", "процедура",
            "вид услуги", "service name",
        ).forEach { put(it, ImportColumn.SERVICE) }

        // ── Phase 2: the rest of the client card every competing CRM exports ──────────────
        listOf(
            "фамилия", "last name", "family name", "surname", "фамилия клиента",
        ).forEach { put(it, ImportColumn.LAST_NAME) }

        listOf(
            "отчество", "middle name", "patronymic",
        ).forEach { put(it, ImportColumn.MIDDLE_NAME) }

        listOf(
            "дополнительный телефон", "доп телефон", "второй телефон", "additional phone",
            "phone 2", "телефон 2", "доп тел", "другой телефон",
        ).forEach { put(it, ImportColumn.PHONE_EXTRA) }

        listOf(
            "пол", "gender", "sex",
        ).forEach { put(it, ImportColumn.GENDER) }

        listOf(
            "скидка", "discount", "скидка %", "персональная скидка", "скидка процент",
        ).forEach { put(it, ImportColumn.DISCOUNT) }

        listOf(
            "карта", "card", "№ карты", "номер карты", "card number", "карта клиента",
            "дисконтная карта",
        ).forEach { put(it, ImportColumn.CARD) }

        // Арника ships categories on a separate denormalised sheet; YCLIENTS/Fresha put them inline.
        listOf(
            "категория", "категории", "тег", "теги", "метки", "метка", "tags", "tag", "labels",
            "label", "category", "categories", "группа", "группы",
        ).forEach { put(it, ImportColumn.TAGS) }
    }
}
