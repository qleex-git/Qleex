package com.qleex.clientnotes.importing

import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.PhoneNormalizer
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
class CsvClientParser {

    /**
     * The first rows of the file as a plain grid, for the `/inspect` stage that builds the manual
     * column-mapping UI. Uses the SAME decode + delimiter + CSV dialect as [parse], so the row and
     * column indices the master picks mean exactly the same thing here and there.
     */
    fun grid(bytes: ByteArray, limit: Int = HeaderMatcher.SCAN_ROWS): List<List<String>> {
        val text = decodeChecked(bytes)
        csvFormat(sniffDelimiter(text)).parse(CharArrayReader(text.toCharArray())).use { parser ->
            val out = ArrayList<List<String>>(limit)
            for (record in parser) {
                if (out.size >= limit) break
                out.add(record.toList().take(MAX_COLS))
            }
            return out
        }
    }

    fun parse(bytes: ByteArray, mapping: ImportMapping? = null): CsvParseResult {
        val text = decodeChecked(bytes)

        csvFormat(sniffDelimiter(text)).parse(CharArrayReader(text.toCharArray())).use { parser ->
            val records = parser.iterator()

            // Buffer the header-scan window so the header row can be DETECTED (or an explicit
            // headerRow honoured) without re-reading the input; the rest of the file still streams.
            val buffered = ArrayList<CSVRecord>(HeaderMatcher.SCAN_ROWS)
            while (records.hasNext() && buffered.size < HeaderMatcher.SCAN_ROWS) buffered.add(records.next())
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
            // Lowest file-column index wins if the master pointed two columns at the same field.
            mapping.columns.orEmpty().entries
                .filter { it.key in headers.indices }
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

        val rawName = cell(ImportColumn.NAME)
        val rawPhone = cell(ImportColumn.PHONE)
        val rawEmail = cell(ImportColumn.EMAIL)
        val rawBirthday = cell(ImportColumn.BIRTHDAY)
        val rawNote = cell(ImportColumn.NOTE)
        val rawVisitDate = cell(ImportColumn.VISIT_DATE)
        val rawSpend = cell(ImportColumn.SPEND)
        val rawVisits = cell(ImportColumn.VISITS)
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

        val birthday = rawBirthday?.let { parseDate(it) }
        if (rawBirthday != null && birthday == null) {
            degraded = true
            issues.add("Дата рождения «$rawBirthday» не распознана")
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

        val usable = !name.isNullOrBlank() || phoneE164 != null
        if (!usable) issues.add("Нет имени и телефона — строка будет пропущена")

        return ParsedClientRow(
            rowNumber = rowNum, name = name, phoneRaw = rawPhone?.take(40), phoneE164 = phoneE164,
            email = email, birthday = birthday, note = note,
            lastVisitAt = lastVisitAt, spendKopecks = spendKopecks, visitCount = visitCount,
            degraded = degraded, issues = issues.toList(),
        )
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
     * Score candidate delimiters over the first lines, not just the first one: when a 1С dump opens
     * with a delimiter-free title line, judging by that line alone would pick the `,` fallback and
     * shred a perfectly good `;`-separated file.
     */
    private fun sniffDelimiter(text: String): Char {
        val lines = text.lineSequence().filter { it.isNotBlank() }.take(DELIMITER_SNIFF_LINES).toList()
        if (lines.isEmpty()) return ','
        val best = listOf(';', ',', '\t').maxByOrNull { d -> lines.sumOf { line -> line.count { it == d } } } ?: ','
        return if (lines.sumOf { line -> line.count { it == best } } > 0) best else ','
    }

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

        private const val DELIMITER_SNIFF_LINES = 10
        private val WS = Regex("\\s+")
        private val WINDOWS_1251: Charset = Charset.forName("windows-1251")

        // Арника ships «День рождения» as ДД.ММ.ГГГГ and «Дата последнего визита» as ГГГГ.ММ.ДД in the
        // SAME file, so the whole set is tried per cell rather than pinned per file.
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
