package com.qleex.clientnotes.importing

import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.clientnotes.enums.ClientGender
import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.dto.ParsedClientRow
import com.qleex.clientnotes.importing.enums.ImportColumn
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
import java.time.Clock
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
 *  - delimiter auto-sniffed (`,` / `;` / TAB) across the first lines — RU Excel writes `;`;
 *  - header ROW auto-detected (a 1С «Вывести список…» dump has a title line above the table);
 *  - column mapping by header aliases ([HeaderMatcher]) OR, when the master mapped the columns by
 *    hand in the UI, by the explicit [ImportMapping] — which always wins over the guess;
 *  - per-row degrade: a bad phone/email/date spoils only that field (reported), never the batch;
 *  - hard caps: [MAX_FILE_BYTES] and [MAX_ROWS] (excess counted but not retained → `truncated`).
 *
 * CSV/formula-injection is handled at the OUTPUT boundary by [com.qleex.common.CsvSanitizer]; here we
 * only strip control/bidi chars and length-cap (via [TextNormalizer]) — we never mangle a real name.
 */
@Component
class CsvClientParser(
    /** Only used to reject a birthday in the future; defaulted so tests can construct the parser bare. */
    private val clock: Clock = Clock.systemUTC(),
) {

    /**
     * The first rows of the file as a plain grid, for the `/inspect` stage that builds the manual
     * column-mapping UI. Uses the SAME decode + delimiter + CSV dialect as [parse], so the row and
     * column indices the master picks mean exactly the same thing here and there.
     */
    fun grid(bytes: ByteArray, limit: Int = HeaderMatcher.SCAN_ROWS): List<List<String>> {
        val text = decodeChecked(bytes)
        csvFormat(sniffDelimiter(text, limit + 2)).parse(CharArrayReader(text.toCharArray())).use { parser ->
            val out = ArrayList<List<String>>(minOf(limit, HeaderMatcher.SCAN_ROWS))
            for (record in parser) {
                if (out.size >= limit) break
                out.add(record.toList().take(MAX_COLS))
            }
            return out
        }
    }

    fun parse(bytes: ByteArray, mapping: ImportMapping? = null): CsvParseResult {
        val text = decodeChecked(bytes)

        // Sniffing must see at least as far as the header row can sit (auto-detected or pinned).
        val sniffLines = maxOf(HeaderMatcher.SCAN_ROWS, (mapping?.headerRow ?: 0) + 2)
        csvFormat(sniffDelimiter(text, sniffLines)).parse(CharArrayReader(text.toCharArray())).use { parser ->
            val records = parser.iterator()

            // Buffer the header-scan window so the header row can be DETECTED (or an explicit
            // headerRow honoured) without re-reading the input; the rest of the file still streams.
            // An explicit headerRow may sit BELOW the auto-detection window (ImportMapping allows up
            // to MAX_HEADER_ROW), so the buffer grows to reach it — otherwise every pinned row ≥ 20
            // failed with a "в файле нет такой строки" that was simply untrue.
            val bufferTarget = maxOf(HeaderMatcher.SCAN_ROWS, (mapping?.headerRow ?: 0) + 1)
            val buffered = ArrayList<CSVRecord>(minOf(bufferTarget, HeaderMatcher.SCAN_ROWS))
            while (records.hasNext() && buffered.size < bufferTarget) buffered.add(records.next())
            if (buffered.isEmpty()) throw BusinessRuleException("Файл пуст")

            val headerRow = resolveHeaderRow(buffered.map { it.toList() }, mapping)
            if (headerRow >= buffered.size) {
                throw BusinessRuleException("В файле нет строки ${headerRow + 1} — выберите другую строку заголовка")
            }
            val headers = buffered[headerRow].toList().take(MAX_COLS)
            val cols = resolveColumns(headers, mapping)

            val rows = ArrayList<ParsedClientRow>()
            var nonBlank = 0
            var truncated = false
            var dataRowNum = 0

            fun consume(record: CSVRecord) {
                dataRowNum++
                val row = parseRecord(record, cols, dataRowNum) ?: return // null = fully-blank row
                nonBlank++
                if (rows.size < MAX_ROWS) rows.add(row) else truncated = true
            }

            for (i in (headerRow + 1) until buffered.size) consume(buffered[i])
            while (records.hasNext()) consume(records.next())

            return CsvParseResult(
                rows = rows,
                totalRows = nonBlank,
                truncated = truncated,
                mappedColumns = cols.keys.map { it.name }.toSet(),
                format = ImportSource.CSV,
                headerRow = headerRow,
            )
        }
    }

    /**
     * Explicit mapping wins; otherwise match the header cells against [HeaderMatcher]. Either way the
     * file must yield a name or a phone — without one a row cannot identify a client. The rejection
     * message points at the manual mapping, because a miss here is expected (no RU vendor documents
     * its export layout) and must be recoverable inside the wizard.
     */
    private fun resolveColumns(headers: List<String>, mapping: ImportMapping?): Map<ImportColumn, Int> {
        val result = LinkedHashMap<ImportColumn, Int>()
        if (mapping != null && mapping.hasColumns) {
            // Bound by MAX_COLS, NOT by the header row's width: a header row can be SHORTER than the
            // data rows (a trailing column with no header is common in RU exports). Filtering against
            // `headers.indices` silently dropped exactly those columns — the master picked a field and
            // it never arrived. Per-cell reads are already bounds-checked in `parseRecord`.
            mapping.columns.orEmpty().entries
                .filter { it.key in 0 until MAX_COLS }
                .sortedBy { it.key }
                .forEach { (idx, col) -> result.putIfAbsent(col, idx) }
            if (ImportColumn.IDENTIFYING.none { it in result }) {
                throw BusinessRuleException("Укажите, какая колонка содержит имя или телефон клиента.")
            }
            return result
        }

        headers.forEachIndexed { idx, raw ->
            val col = HeaderMatcher.match(raw) ?: return@forEachIndexed
            result.putIfAbsent(col, idx) // first matching column wins
        }
        if (ImportColumn.IDENTIFYING.none { it in result }) {
            throw BusinessRuleException(
                "Не удалось распознать колонки. Сопоставьте их вручную — укажите, где имя и телефон.",
            )
        }
        return result
    }

    private fun resolveHeaderRow(grid: List<List<String>>, mapping: ImportMapping?): Int {
        val explicit = mapping?.headerRow ?: return HeaderMatcher.detectHeaderRow(grid)
        if (explicit < 0 || explicit > ImportMapping.MAX_HEADER_ROW) {
            throw BusinessRuleException("Некорректная строка заголовка")
        }
        return explicit
    }

    private fun parseRecord(rec: CSVRecord, cols: Map<ImportColumn, Int>, rowNum: Int): ParsedClientRow? {
        fun cell(c: ImportColumn): String? {
            val i = cols[c] ?: return null
            val v = if (i < rec.size()) rec.get(i) else null
            return v?.takeIf { it.isNotBlank() }
        }

        // Name may arrive as one column or as Фамилия/Имя/Отчество (Арника, YCLIENTS with ФИО on).
        val rawNameParts = ImportColumn.NAME_PARTS.mapNotNull { cell(it) }
        val rawPhone = cell(ImportColumn.PHONE)
        val rawPhoneExtra = cell(ImportColumn.PHONE_EXTRA)
        val rawEmail = cell(ImportColumn.EMAIL)
        val rawBirthday = cell(ImportColumn.BIRTHDAY)
        val rawNote = cell(ImportColumn.NOTE)
        val rawVisitDate = cell(ImportColumn.VISIT_DATE)
        val rawSpend = cell(ImportColumn.SPEND)
        val rawVisits = cell(ImportColumn.VISITS)
        val rawGender = cell(ImportColumn.GENDER)
        val rawDiscount = cell(ImportColumn.DISCOUNT)
        val rawCard = cell(ImportColumn.CARD)
        val rawTags = cell(ImportColumn.TAGS)
        val rawService = cell(ImportColumn.SERVICE)
        if (rawNameParts.isEmpty() && rawPhone == null && rawPhoneExtra == null && rawEmail == null &&
            rawBirthday == null && rawNote == null && rawVisitDate == null && rawSpend == null &&
            rawVisits == null && rawGender == null && rawDiscount == null && rawCard == null &&
            rawTags == null && rawService == null
        ) {
            return null
        }

        val issues = mutableListOf<String>()
        var degraded = false

        // Official RU order (Фамилия Имя Отчество) — it is what the source files use and what sorts
        // correctly in a client list. Tokens are de-duplicated because a file can carry BOTH a
        // full-name column and a separate surname (legacy Google Contacts ships «Name» + «Family
        // Name»; some RU exports ship «ФИО» + «Фамилия») — joining them blindly produced
        // «Иванов Иван Иванов» on every row.
        val name = TextNormalizer.normalizeOrNull(composeName(rawNameParts), 200)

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

        val parsedBirthday = rawBirthday?.let { parseDate(it) }
        // A future birthday is rejected DOWNSTREAM by ClientNoteService — and commit() is one
        // transaction, so letting it through means a single mis-mapped column (say «Дата следующей
        // записи» pointed at ДР) aborts the ENTIRE import with a message that names no row. Degrade
        // it here instead: the row still imports, the problem is reported against that row.
        val birthday = parsedBirthday?.takeIf { !it.isAfter(LocalDate.now(clock)) }
        if (rawBirthday != null && birthday == null) {
            degraded = true
            // Google exports year-less birthdays as `--MM-DD` and YCLIENTS accepts `ДД-ММ`. We refuse
            // to invent a year: a fabricated 1900 would show up in the master's CRM as fact. Say
            // exactly what happened so they can fill it in, instead of a generic "не распознана".
            issues.add(
                when {
                    parsedBirthday != null -> "Дата рождения «$rawBirthday» в будущем — не импортирована"
                    isYearlessDate(rawBirthday) -> "Дата рождения «$rawBirthday» без года — не импортирована"
                    else -> "Дата рождения «$rawBirthday» не распознана"
                },
            )
        }

        val note = TextNormalizer.normalizeOrNull(rawNote, 2000)

        // T1.2 visit-history (aggregate-per-client): last-visit date + total spent + visit count.
        val lastVisitAt = rawVisitDate?.let { parseDate(it) }
        if (rawVisitDate != null && lastVisitAt == null) {
            degraded = true
            issues.add("Дата визита «$rawVisitDate» не распознана")
        }
        val spendKopecks = rawSpend?.let { parseSpendKopecks(it) }
        val visitCount = rawVisits?.filter { it.isDigit() }?.toIntOrNull()?.takeIf { it in 1..1_000_000 }

        // A second phone is a CRM attribute, not an identity — a bad one is dropped quietly-but-noted
        // and never blocks the row (the primary phone is what dedup and login care about).
        var phoneExtra: String? = null
        if (rawPhoneExtra != null) {
            phoneExtra = try {
                PhoneNormalizer.normalize(rawPhoneExtra)
            } catch (_: BusinessRuleException) {
                degraded = true
                issues.add("Дополнительный телефон «$rawPhoneExtra» не распознан")
                null
            }
        }

        val gender = ClientGender.parse(rawGender)
        if (rawGender != null && gender == null) {
            degraded = true
            issues.add("Пол «$rawGender» не распознан")
        }

        val discount = rawDiscount?.let { parseDiscountPercent(it) }
        if (rawDiscount != null && discount == null) {
            degraded = true
            issues.add("Скидка «$rawDiscount» не распознана (ожидается 0–100)")
        }

        val cardNumber = TextNormalizer.normalizeOrNull(rawCard, MAX_CARD_LEN)
        val tags = parseTags(rawTags)

        val usable = !name.isNullOrBlank() || phoneE164 != null
        if (!usable) issues.add("Нет имени и телефона — строка будет пропущена")

        return ParsedClientRow(
            rowNumber = rowNum, name = name, phoneRaw = rawPhone?.take(40), phoneE164 = phoneE164,
            email = email, birthday = birthday, note = note,
            lastVisitAt = lastVisitAt, spendKopecks = spendKopecks, visitCount = visitCount,
            phoneExtraE164 = phoneExtra, gender = gender, discountPercent = discount,
            cardNumber = cardNumber, tags = tags,
            serviceName = TextNormalizer.normalizeOrNull(rawService, MAX_SERVICE_LEN),
            degraded = degraded, issues = issues.toList(),
        )
    }

    /**
     * Join the mapped name columns, dropping a token that already appears in another part. Real
     * people rarely repeat a word in their own name, while files that carry both a combined and a
     * split name always do.
     */
    private fun composeName(parts: List<String>): String {
        val seen = HashSet<String>()
        return parts
            .flatMap { it.trim().split(WS) }
            .filter { it.isNotBlank() && seen.add(it.lowercase()) }
            .joinToString(" ")
    }

    /** «15», «15%», «15 %» → 15. Anything outside 0..100 is a mis-mapped column, not a discount. */
    private fun parseDiscountPercent(raw: String): Int? =
        raw.filter { it.isDigit() }.toIntOrNull()?.takeIf { it in 0..100 }

    /**
     * Category/tag cells hold a list in one cell; vendors disagree on the separator, so accept all the
     * common ones. Bounded per row — a mis-mapped free-text column must not mint 500 tags.
     */
    private fun parseTags(raw: String?): List<String> {
        if (raw == null) return emptyList()
        // NOT '/': «мани/педи», «мужская стрижка/борода» are single categories in this market, and
        // splitting them would pollute the master's tag list with fragments.
        return raw.split(',', ';', '|')
            .mapNotNull { TextNormalizer.normalizeOrNull(it.trim(), MAX_TAG_LEN) }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .take(MAX_TAGS_PER_ROW)
    }

    private fun csvFormat(delimiter: Char): CSVFormat =
        CSVFormat.DEFAULT.builder()
            .setDelimiter(delimiter)
            .setIgnoreSurroundingSpaces(true)
            .setIgnoreEmptyLines(true)
            .setTrim(true)
            .setAllowMissingColumnNames(true)
            .get()

    private fun decodeChecked(bytes: ByteArray): String {
        if (bytes.isEmpty()) throw BusinessRuleException("Файл пуст")
        if (bytes.size > MAX_FILE_BYTES) {
            throw BusinessRuleException("Файл слишком большой (макс ${MAX_FILE_BYTES / 1024 / 1024} МБ)")
        }
        return decode(bytes)
    }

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

    /**
     * Pick the delimiter that yields a CONSISTENT column count across the first lines — not the one
     * that merely occurs most often.
     *
     * Raw frequency is wrong in both directions. Judging by the first line alone lets a 1С dump's
     * delimiter-free title line push a good `;` file into the `,` fallback. Summing raw counts over
     * many lines is worse: in `Анна;+7900…;Любит кофе, чай, круассаны` the commas are ORDINARY TEXT
     * inside a `;`-separated file — they need no quoting, so no amount of quote-awareness helps — yet
     * they out-number the real delimiters and shred the whole file into one garbage column.
     *
     * Consistency separates the two cleanly: a real delimiter produces the same field count on every
     * data line, while text punctuation produces a ragged one. Single-field lines carry no evidence
     * either way (title blocks) and are ignored.
     */
    private fun sniffDelimiter(text: String, minLines: Int): Char {
        // The window must reach at least as far as the header can be, otherwise a long preamble of
        // delimiter-free junk (a 25-line 1С report head) blinds the sniffer and everything falls back
        // to the `,` default.
        val window = minLines.coerceIn(DELIMITER_SNIFF_LINES, MAX_SNIFF_LINES)
        val lines = text.lineSequence().filter { it.isNotBlank() }.take(window).toList()
        if (lines.isEmpty()) return ','

        var best = ','
        var bestConsistency = -1.0
        var bestFirstSplit = Int.MAX_VALUE
        var bestFields = 0

        for (d in DELIMITER_CANDIDATES) {
            val counts = lines.map { countOutsideQuotes(it, d) + 1 }
            // Everything above the first line this delimiter actually splits is preamble — judging a
            // candidate on lines it was never present in would punish the real delimiter.
            val firstSplit = counts.indexOfFirst { it > 1 }
            if (firstSplit < 0) continue
            val tail = counts.drop(firstSplit)
            val modal = tail.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: continue
            if (modal <= 1) continue
            val consistency = tail.count { it == modal }.toDouble() / tail.size

            // Ranked by: how uniformly it splits → how early it starts splitting → how many columns.
            // "Earliest" is what beats text punctuation: in a `;` file whose note column contains
            // commas, `;` splits from the HEADER line while `,` only starts on the first data row.
            val better = when {
                consistency != bestConsistency -> consistency > bestConsistency
                firstSplit != bestFirstSplit -> firstSplit < bestFirstSplit
                else -> modal > bestFields
            }
            if (better) {
                best = d
                bestConsistency = consistency
                bestFirstSplit = firstSplit
                bestFields = modal
            }
        }
        return best
    }

    /** Delimiter occurrences outside double quotes — a quoted `"Петров, Иван"` is one field, not two. */
    private fun countOutsideQuotes(line: String, delimiter: Char): Int {
        var inQuotes = false
        var count = 0
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == delimiter && !inQuotes -> count++
            }
        }
        return count
    }

    /** `--07-04` (Google), `04-07` / `04.07` (YCLIENTS) — a real date the file just has no year for. */
    private fun isYearlessDate(raw: String): Boolean = YEARLESS_DATE.matches(raw.trim())

    private fun parseDate(raw: String): LocalDate? {
        val t = raw.trim()
        for (f in DATE_FORMATS) {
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
        const val MAX_COLS = 64
        const val MAX_CARD_LEN = 64 // matches the client_notes.card_number CHECK
        // MUST match master_tags_name_check (char_length(name) <= 30): a longer tag would fail the
        // INSERT, and since commit() is one transaction that would discard the whole import.
        const val MAX_TAG_LEN = 30
        const val MAX_SERVICE_LEN = 200 // matches imported_visit.service_name
        const val MAX_TAGS_PER_ROW = 10 // mirrors MasterTagService.MAX_TAGS_PER_CLIENT

        // Floor matches the header-detection window; the ceiling bounds the scan on a huge file.
        private const val DELIMITER_SNIFF_LINES = HeaderMatcher.SCAN_ROWS
        private const val MAX_SNIFF_LINES = ImportMapping.MAX_HEADER_ROW + 5
        private val DELIMITER_CANDIDATES = listOf(';', ',', '\t')
        private val WS = Regex("\\s+")
        private val WINDOWS_1251: Charset = Charset.forName("windows-1251")

        // `--MM-DD` (Google Contacts) and `ДД-ММ` / `ДД.ММ` (YCLIENTS): a genuine date with no year.
        private val YEARLESS_DATE = Regex("^(--)?\\d{1,2}[-./]\\d{1,2}$")

        // Арника ships «День рождения» as ДД.ММ.ГГГГ and «Дата последнего визита» as ГГГГ.ММ.ДД in the
        // SAME file, so the whole set is tried per cell rather than pinned per file. Day-first is tried
        // before any month-first reading — this market writes ДД.ММ, and a silent US reading would turn
        // 03.04 into March 4th for a whole base.
        private val DATE_FORMATS = listOf(
            "dd.MM.yyyy", "yyyy-MM-dd", "dd/MM/yyyy", "d.M.yyyy", "dd-MM-yyyy", "yyyy.MM.dd", "yyyy/MM/dd",
        ).map { DateTimeFormatter.ofPattern(it) }
    }
}

/**
 * Result of parsing one uploaded file. [rows] is capped at [CsvClientParser.MAX_ROWS]; [totalRows] is
 * the count of non-blank data rows seen (so a [truncated] preview can report "showing first N of M").
 * [headerRow] is the 0-based row the headers were read from — echoed back so the UI can show which
 * row was used and offer a different one.
 */
data class CsvParseResult(
    val rows: List<ParsedClientRow>,
    val totalRows: Int,
    val truncated: Boolean,
    val mappedColumns: Set<String>,
    val format: ImportSource = ImportSource.CSV,
    val headerRow: Int = 0,
    val sheetIndex: Int = 0,
)
