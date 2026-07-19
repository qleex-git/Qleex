package com.qleex.clientnotes.importing

import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.clientnotes.importing.dto.ParsedClientRow
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVRecord
import org.springframework.stereotype.Component
import java.io.CharArrayReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * T1.2 — parses a master-uploaded CSV of their client base into [ParsedClientRow]s. Pure logic (no
 * DB, no Spring deps) so it is trivially unit-testable; the import service consumes the result and
 * does dedup/preview/commit.
 *
 * Resilience + safety:
 *  - charset: UTF-8 (BOM-stripped) with a windows-1251 fallback for legacy RU Excel exports;
 *  - delimiter auto-sniffed (`,` / `;` / TAB) from the header line — RU Excel writes `;`;
 *  - column mapping by case/punctuation-insensitive header aliases (covers YCLIENTS/DIKIDI/Altegio/
 *    Fresha RU+EN headers) — needs at least a name OR phone column, else the file is rejected;
 *  - per-row degrade: a bad phone/email/date spoils only that field (reported), never the batch;
 *  - hard caps: [MAX_FILE_BYTES] and [MAX_ROWS] (excess counted but not retained → `truncated`).
 *
 * CSV/formula-injection is handled at the OUTPUT boundary by [com.qleex.common.CsvSanitizer]; here we
 * only strip control/bidi chars and length-cap (via [TextNormalizer]) — we never mangle a real name.
 */
@Component
class CsvClientParser {

    private enum class Col { NAME, PHONE, EMAIL, BIRTHDAY, NOTE, VISIT_DATE, SPEND, VISITS }

    fun parse(bytes: ByteArray): CsvParseResult {
        if (bytes.isEmpty()) throw BusinessRuleException("Файл пуст")
        if (bytes.size > MAX_FILE_BYTES) {
            throw BusinessRuleException("Файл слишком большой (макс ${MAX_FILE_BYTES / 1024 / 1024} МБ)")
        }

        val text = decode(bytes)
        val delimiter = sniffDelimiter(text)

        val format = CSVFormat.DEFAULT.builder()
            .setDelimiter(delimiter)
            .setHeader()
            .setSkipHeaderRecord(true)
            .setIgnoreSurroundingSpaces(true)
            .setIgnoreEmptyLines(true)
            .setTrim(true)
            .setAllowMissingColumnNames(true)
            .setDuplicateHeaderMode(org.apache.commons.csv.DuplicateHeaderMode.ALLOW_ALL)
            .get()

        format.parse(CharArrayReader(text.toCharArray())).use { parser ->
            val cols = mapColumns(parser.headerNames)
            if (cols[Col.NAME] == null && cols[Col.PHONE] == null) {
                throw BusinessRuleException("Не распознаны колонки. Нужен хотя бы столбец «Имя» или «Телефон».")
            }

            val rows = ArrayList<ParsedClientRow>()
            var nonBlank = 0
            var truncated = false
            var dataRowNum = 0
            for (record in parser) {
                dataRowNum++
                val row = parseRecord(record, cols, dataRowNum) ?: continue // null = fully-blank row
                nonBlank++
                if (rows.size < MAX_ROWS) rows.add(row) else truncated = true
            }
            return CsvParseResult(
                rows = rows,
                totalRows = nonBlank,
                truncated = truncated,
                mappedColumns = cols.keys.map { it.name }.toSet(),
                format = ImportSource.CSV,
            )
        }
    }

    private fun parseRecord(rec: CSVRecord, cols: Map<Col, Int>, rowNum: Int): ParsedClientRow? {
        fun cell(c: Col): String? {
            val i = cols[c] ?: return null
            val v = if (i < rec.size()) rec.get(i) else null
            return v?.takeIf { it.isNotBlank() }
        }

        val rawName = cell(Col.NAME)
        val rawPhone = cell(Col.PHONE)
        val rawEmail = cell(Col.EMAIL)
        val rawBirthday = cell(Col.BIRTHDAY)
        val rawNote = cell(Col.NOTE)
        val rawVisitDate = cell(Col.VISIT_DATE)
        val rawSpend = cell(Col.SPEND)
        val rawVisits = cell(Col.VISITS)
        if (rawName == null && rawPhone == null && rawEmail == null && rawBirthday == null && rawNote == null &&
            rawVisitDate == null && rawSpend == null && rawVisits == null
        ) {
            return null
        }

        val issues = mutableListOf<String>()
        var degraded = false

        val name = TextNormalizer.normalizeOrNull(rawName, 200)

        var phoneE164: String? = null
        if (rawPhone != null) {
            try {
                phoneE164 = PhoneNormalizer.normalize(rawPhone)
            } catch (_: BusinessRuleException) {
                degraded = true
                issues.add("Телефон «$rawPhone» не распознан — сохранено только имя")
            }
        }

        var email: String? = null
        if (rawEmail != null) {
            try {
                email = EmailNormalizer.normalize(rawEmail)
            } catch (_: BusinessRuleException) {
                degraded = true
                issues.add("Email «$rawEmail» не распознан")
            }
        }

        val birthday = rawBirthday?.let { parseBirthday(it) }
        if (rawBirthday != null && birthday == null) {
            degraded = true
            issues.add("Дата рождения «$rawBirthday» не распознана")
        }

        val note = TextNormalizer.normalizeOrNull(rawNote, 2000)

        // T1.2 visit-history (aggregate-per-client): last-visit date + total spent + visit count.
        val lastVisitAt = rawVisitDate?.let { parseBirthday(it) } // same date formats as birthday
        if (rawVisitDate != null && lastVisitAt == null) {
            degraded = true
            issues.add("Дата визита «$rawVisitDate» не распознана")
        }
        val spendKopecks = rawSpend?.let { parseSpendKopecks(it) }
        val visitCount = rawVisits?.filter { it.isDigit() }?.toIntOrNull()?.takeIf { it in 1..1_000_000 }

        val usable = !name.isNullOrBlank() || phoneE164 != null
        if (!usable) issues.add("Нет имени и телефона — строка будет пропущена")

        return ParsedClientRow(
            rowNumber = rowNum, name = name, phoneRaw = rawPhone?.take(40), phoneE164 = phoneE164,
            email = email, birthday = birthday, note = note,
            lastVisitAt = lastVisitAt, spendKopecks = spendKopecks, visitCount = visitCount,
            degraded = degraded, issues = issues.toList(),
        )
    }

    /** Maps file headers → canonical columns by INDEX (position) — robust against duplicate/blank headers. */
    private fun mapColumns(headers: List<String>): Map<Col, Int> {
        val result = LinkedHashMap<Col, Int>()
        headers.forEachIndexed { idx, raw ->
            val col = HEADER_ALIASES[normalizeHeader(raw)] ?: return@forEachIndexed
            result.putIfAbsent(col, idx) // first matching column wins
        }
        return result
    }

    private fun normalizeHeader(h: String): String =
        h.lowercase().replace(PUNCT, " ").replace(WS, " ").trim()

    private fun decode(bytes: ByteArray): String {
        // UTF-8 BOM → strip + decode UTF-8.
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        // Strict UTF-8; on malformed bytes assume legacy windows-1251 (the dominant RU Excel encoding).
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            String(bytes, WINDOWS_1251)
        }
    }

    private fun sniffDelimiter(text: String): Char {
        val header = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return ','
        val best = listOf(';', ',', '\t').maxByOrNull { d -> header.count { it == d } } ?: ','
        return if (header.count { it == best } > 0) best else ','
    }

    private fun parseBirthday(raw: String): LocalDate? {
        val t = raw.trim()
        for (f in BIRTHDAY_FORMATS) {
            try {
                return LocalDate.parse(t, f)
            } catch (_: DateTimeParseException) {
                // try the next format
            }
        }
        return null
    }

    /** Parse a rubles amount ("15000" / "15 000" / "15000.50") → kopecks (integer rubles × 100). */
    private fun parseSpendKopecks(raw: String): Long? {
        val rubles = raw.replace(WS, "").substringBefore('.').substringBefore(',').filter { it.isDigit() }.toLongOrNull()
            ?: return null
        return if (rubles in 0..100_000_000) rubles * 100 else null // cap at 100M ₽ (sanity, money is Long)
    }

    companion object {
        const val MAX_FILE_BYTES = 10 * 1024 * 1024 // 10 MB — also bounds the row-scan cost
        const val MAX_ROWS = 10_000 // parity with DIKIDI's import cap; leaves room for per-visit history

        private val PUNCT = Regex("[._:\\-]+")
        private val WS = Regex("\\s+")
        private val WINDOWS_1251: Charset = Charset.forName("windows-1251")

        private val BIRTHDAY_FORMATS = listOf("dd.MM.yyyy", "yyyy-MM-dd", "dd/MM/yyyy", "d.M.yyyy", "dd-MM-yyyy")
            .map { DateTimeFormatter.ofPattern(it) }

        private val HEADER_ALIASES: Map<String, Col> = buildMap {
            listOf("имя", "name", "клиент", "client", "фио", "ф и о", "имя клиента", "contact", "контакт",
                "full name", "customer", "имя и фамилия", "клиент имя").forEach { put(it, Col.NAME) }
            listOf("телефон", "phone", "тел", "номер", "mobile", "phone number", "номер телефона",
                "тел номер", "mobile phone", "сотовый", "телефон клиента").forEach { put(it, Col.PHONE) }
            listOf("email", "e mail", "почта", "эл почта", "mail", "электронная почта").forEach { put(it, Col.EMAIL) }
            listOf("др", "дата рождения", "birthday", "birth date", "др клиента", "день рождения",
                "birthdate", "dob").forEach { put(it, Col.BIRTHDAY) }
            listOf("заметка", "note", "комментарий", "comment", "notes", "примечание", "о клиенте",
                "заметки", "comments").forEach { put(it, Col.NOTE) }
            // T1.2 visit-history (aggregate-per-client columns in YCLIENTS/DIKIDI/Altegio client exports)
            listOf("последний визит", "дата визита", "дата последнего визита", "last visit", "visit date",
                "последнее посещение", "last visit date").forEach { put(it, Col.VISIT_DATE) }
            // "потратил"/"оплатил" are the literal YCLIENTS headers; "сумма продаж"/"баланс" are Арника's.
            listOf("сумма", "потрачено", "потратил", "оплатил", "всего потрачено", "оборот", "spent",
                "total spent", "total paid", "paid", "total", "выручка", "сумма визитов", "сумма продаж",
                "баланс", "потрачено всего").forEach { put(it, Col.SPEND) }
            listOf("визитов", "посещений", "кол во визитов", "количество визитов", "visits", "visit count",
                "число визитов", "визиты").forEach { put(it, Col.VISITS) }
        }
    }
}

/**
 * Result of parsing one uploaded file. [rows] is capped at [CsvClientParser.MAX_ROWS]; [totalRows] is
 * the count of non-blank data rows seen (so a [truncated] preview can report "showing first N of M").
 */
data class CsvParseResult(
    val rows: List<ParsedClientRow>,
    val totalRows: Int,
    val truncated: Boolean,
    val mappedColumns: Set<String>,
    val format: ImportSource = ImportSource.CSV,
)
