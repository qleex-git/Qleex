package com.qleex.clientnotes.importing

import com.qleex.clientnotes.enums.ClientGender
import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.enums.ImportColumn
import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate

class CsvClientParserTest {

    private val parser = CsvClientParser()

    private fun parse(text: String, charset: java.nio.charset.Charset = Charsets.UTF_8) =
        parser.parse(text.toByteArray(charset))

    @Test
    fun `parses a well-formed UTF-8 comma CSV`() {
        val res = parse(
            """
            name,phone,email
            Анна Петрова,+79001234567,anna@example.com
            Иван,89005556677,
            """.trimIndent(),
        )
        assertEquals(2, res.totalRows)
        assertFalse(res.truncated)
        val anna = res.rows[0]
        assertEquals("Анна Петрова", anna.name)
        assertEquals("+79001234567", anna.phoneE164)
        assertEquals("anna@example.com", anna.email)
        assertTrue(anna.usable)
        // 8XXXXXXXXXX → +7XXXXXXXXXX
        assertEquals("+79005556677", res.rows[1].phoneE164)
    }

    @Test
    fun `auto-detects semicolon delimiter (RU Excel)`() {
        val res = parse("Имя;Телефон\nМария;+79111112233")
        assertEquals(1, res.totalRows)
        assertEquals("Мария", res.rows[0].name)
        assertEquals("+79111112233", res.rows[0].phoneE164)
    }

    @Test
    fun `maps RU header aliases incl birthday and note`() {
        val res = parse("Клиент;Номер телефона;Почта;Дата рождения;Комментарий\nОльга;+79001112233;o@x.ru;15.03.1990;любит кофе")
        assertTrue(res.mappedColumns.containsAll(setOf("NAME", "PHONE", "EMAIL", "BIRTHDAY", "NOTE")))
        val r = res.rows[0]
        assertEquals("Ольга", r.name)
        assertEquals("o@x.ru", r.email)
        assertEquals(LocalDate.of(1990, 3, 15), r.birthday)
        assertEquals("любит кофе", r.note)
    }

    @Test
    fun `degrades a bad phone to name-only without failing the row`() {
        val res = parse("name,phone\nАнна,не-телефон")
        val r = res.rows[0]
        assertEquals("Анна", r.name)
        assertNull(r.phoneE164)
        assertTrue(r.degraded)
        assertTrue(r.usable) // still importable as a name-only stub
        assertTrue(r.issues.any { it.contains("Телефон") })
    }

    @Test
    fun `skips fully-blank rows`() {
        val res = parse("name,phone\nАнна,+79001234567\n,\nИван,")
        assertEquals(2, res.totalRows) // the empty middle row is dropped
        assertEquals(listOf("Анна", "Иван"), res.rows.map { it.name })
    }

    @Test
    fun `marks a row with neither name nor phone as unusable`() {
        val res = parse("name,phone,email\n,,only@email.com")
        val r = res.rows[0]
        assertFalse(r.usable)
        assertTrue(r.issues.any { it.contains("пропущена") })
    }

    @Test
    fun `strips a UTF-8 BOM on the header`() {
        val bom = "﻿"
        val res = parse("${bom}name,phone\nАнна,+79001234567")
        // If the BOM were not stripped, the header would be "﻿name" and not map to NAME.
        assertEquals("Анна", res.rows[0].name)
        assertEquals("+79001234567", res.rows[0].phoneE164)
    }

    @Test
    fun `falls back to windows-1251 for legacy RU Excel exports`() {
        val res = parse("Имя;Телефон\nЕкатерина;+79005554433", charset = charset("windows-1251"))
        assertEquals("Екатерина", res.rows[0].name)
    }

    @Test
    fun `rejects a file whose columns map to neither name nor phone`() {
        val ex = assertThrows<BusinessRuleException> { parse("foo,bar\n1,2") }
        assertTrue(ex.message!!.contains("колонки"))
    }

    @Test
    fun `rejects an empty file`() {
        assertThrows<BusinessRuleException> { parser.parse(ByteArray(0)) }
    }

    @Test
    fun `rejects an oversize file`() {
        assertThrows<BusinessRuleException> { parser.parse(ByteArray(CsvClientParser.MAX_FILE_BYTES + 1)) }
    }

    @Test
    fun `caps rows at MAX_ROWS and reports the true total as truncated`() {
        val sb = StringBuilder("name,phone\n")
        val n = CsvClientParser.MAX_ROWS + 10
        repeat(n) { sb.append("Client$it,+7900").append("%07d".format(it % 10_000_000)).append('\n') }
        val res = parser.parse(sb.toString().toByteArray())
        assertEquals(CsvClientParser.MAX_ROWS, res.rows.size)
        assertEquals(n, res.totalRows)
        assertTrue(res.truncated)
    }

    @Test
    fun `parses visit-history columns (last visit, spend rubles to kopecks, count)`() {
        val res = parse("Имя;Телефон;Последний визит;Сумма;Визитов\nОльга;+79001112233;15.03.2026;15 000;12")
        val r = res.rows[0]
        assertEquals(java.time.LocalDate.of(2026, 3, 15), r.lastVisitAt)
        assertEquals(1_500_000L, r.spendKopecks) // 15 000 ₽ → kopecks
        assertEquals(12, r.visitCount)
    }

    /**
     * Round-trip guard: a file produced by [com.qleex.clientnotes.ClientExportService] must re-import
     * into this parser without losing a mappable field. The header below is a VERBATIM copy of that
     * service's header line (+ its BOM and `;` delimiter) — if either side's headers drift, this fails.
     * Теги/Сегмент/Рейтинг are intentionally unmapped for now (no Col for them yet) and must be
     * silently ignored, not rejected.
     */
    @Test
    fun `our own full export re-imports without losing a mappable field`() {
        val exported = "﻿" +
            "Имя;Телефон;Email;Теги;Сегмент;Визитов;Последний визит;ДР;Рейтинг;Заметка\n" +
            "Ольга Смирнова;+79001112233;olga@example.com;VIP, ногти;LOYAL;12;15.03.2026;04.07.1990;5;Любит тишину\n"
        val res = parse(exported)

        assertEquals(1, res.totalRows)
        val r = res.rows[0]
        assertEquals("Ольга Смирнова", r.name)
        assertEquals("+79001112233", r.phoneE164)
        assertEquals("olga@example.com", r.email)
        assertEquals(12, r.visitCount)
        assertEquals(LocalDate.of(2026, 3, 15), r.lastVisitAt)
        assertEquals(LocalDate.of(1990, 7, 4), r.birthday)
        assertEquals("Любит тишину", r.note)
        assertFalse(r.degraded)
    }

    @Test
    fun `maps the literal YCLIENTS and Arnica money headers`() {
        // "Потратил" is YCLIENTS' own header; "Сумма продаж" is Арника's. Both must land in SPEND.
        val yclients = parse("Имя;Телефон;Потратил\nАнна;+79001112233;15 000")
        assertEquals(1_500_000L, yclients.rows[0].spendKopecks)

        val arnica = parse("Фамилия;Имя;Телефон;Сумма продаж;Визиты\nСмирнова;Ольга;+79001112244;2500;7")
        assertEquals(250_000L, arnica.rows[0].spendKopecks)
        assertEquals(7, arnica.rows[0].visitCount)
    }

    // ───────────────── Phase 1: header-row detection + manual mapping ─────────────────

    @Test
    fun `skips a 1C-style title block above the header row`() {
        val res = parse(
            """
            Список клиентов
            за период 01.01.2026 — 01.07.2026
            Наименование;Телефон;Комментарий
            Анна Петрова;+79001234567;стрижка
            """.trimIndent(),
        )
        assertEquals(1, res.totalRows)
        assertEquals(2, res.headerRow)
        assertEquals("Анна Петрова", res.rows[0].name)
        assertEquals("+79001234567", res.rows[0].phoneE164)
    }

    @Test
    fun `sniffs the delimiter across lines, not only the first one`() {
        // The title line carries no delimiter at all; judging by it alone would pick the ',' fallback
        // and swallow the whole ';'-separated row into a single column.
        val res = parse("Выгрузка базы\nИмя;Телефон\nАнна;+79001234567")
        assertEquals("+79001234567", res.rows[0].phoneE164)
    }

    /**
     * Regression: commas inside an ordinary note column are NOT quoted in a `;`-separated file (they
     * don't need to be), so a delimiter sniffer that scores raw character frequency across data rows
     * picks `,` and shreds the whole file into one garbage column. Scoring column-count CONSISTENCY
     * is what separates a delimiter from text punctuation.
     */
    @Test
    fun `text commas in a note column do not hijack a semicolon-separated file`() {
        val csv = buildString {
            appendLine("Имя;Телефон;Комментарий")
            repeat(6) { i -> appendLine("Анна$i;+790011122$i$i;Любит кофе, чай, круассаны, мёд") }
        }
        val res = parse(csv)
        assertEquals(6, res.totalRows)
        assertEquals("Анна0", res.rows[0].name)
        assertEquals("+79001112200", res.rows[0].phoneE164)
        assertEquals("Любит кофе, чай, круассаны, мёд", res.rows[0].note)
    }

    @Test
    fun `a genuine comma-separated file is still detected`() {
        val res = parse("Имя,Телефон,Комментарий\nАнна,+79001112233,просто заметка\nОльга,+79001112244,ещё одна")
        assertEquals(2, res.totalRows)
        assertEquals("+79001112233", res.rows[0].phoneE164)
        assertEquals("просто заметка", res.rows[0].note)
    }

    @Test
    fun `an explicit header row below the auto-detection window is honoured`() {
        // ImportMapping allows headerRow up to 200; the 20-row scan buffer must not silently cap it.
        val csv = buildString {
            repeat(25) { appendLine("строка мусора") }
            appendLine("Имя;Телефон")
            appendLine("Анна;+79001112233")
        }
        val res = parser.parse(csv.toByteArray(), ImportMapping(headerRow = 25))
        assertEquals(1, res.totalRows)
        assertEquals("Анна", res.rows[0].name)
        assertEquals("+79001112233", res.rows[0].phoneE164)
    }

    @Test
    fun `explicit mapping overrides unrecognised headers`() {
        val csv = "Столбец А;Столбец Б;Столбец В\nАнна;+79001234567;заметка"
        // Without a mapping the file is rejected — and the message must point at manual mapping.
        val ex = assertThrows<BusinessRuleException> { parse(csv) }
        assertTrue(ex.message!!.contains("вручную"), "message should offer manual mapping: ${ex.message}")

        val mapped = parser.parse(
            csv.toByteArray(),
            ImportMapping(columns = mapOf(0 to ImportColumn.NAME, 1 to ImportColumn.PHONE, 2 to ImportColumn.NOTE)),
        )
        assertEquals("Анна", mapped.rows[0].name)
        assertEquals("+79001234567", mapped.rows[0].phoneE164)
        assertEquals("заметка", mapped.rows[0].note)
    }

    @Test
    fun `explicit mapping wins over a WRONG automatic guess`() {
        // Both columns auto-map to NAME-ish/PHONE-ish headers, but they are swapped in this file.
        val csv = "Телефон;Имя\nАнна;+79001234567"
        val mapped = parser.parse(
            csv.toByteArray(),
            ImportMapping(columns = mapOf(0 to ImportColumn.NAME, 1 to ImportColumn.PHONE)),
        )
        assertEquals("Анна", mapped.rows[0].name)
        assertEquals("+79001234567", mapped.rows[0].phoneE164)
    }

    @Test
    fun `explicit header row overrides the guess`() {
        val csv = "Имя;Телефон\nмусор;мусор\nИмя;Телефон\nАнна;+79001234567"
        val res = parser.parse(csv.toByteArray(), ImportMapping(headerRow = 2))
        assertEquals(1, res.totalRows)
        assertEquals("Анна", res.rows[0].name)
    }

    @Test
    fun `rejects a mapping that identifies no client`() {
        val ex = assertThrows<BusinessRuleException> {
            parser.parse(
                "а;б\n1;2".toByteArray(),
                ImportMapping(columns = mapOf(0 to ImportColumn.NOTE, 1 to ImportColumn.EMAIL)),
            )
        }
        assertTrue(ex.message!!.contains("имя или телефон"))
    }

    @Test
    fun `rejects a header row beyond the end of the file`() {
        assertThrows<BusinessRuleException> {
            parser.parse("Имя;Телефон\nАнна;+79001234567".toByteArray(), ImportMapping(headerRow = 9))
        }
    }

    @Test
    fun `parses Arnica's two date orders inside one file`() {
        // «День рождения» is ДД.ММ.ГГГГ while «Дата последнего визита» is ГГГГ.ММ.ДД — same row.
        val res = parse("Имя;Телефон;День рождения;Дата последнего визита\nОльга;+79001112233;04.07.1990;2026.03.15")
        assertEquals(LocalDate.of(1990, 7, 4), res.rows[0].birthday)
        assertEquals(LocalDate.of(2026, 3, 15), res.rows[0].lastVisitAt)
    }

    /**
     * Regression: the header row can be SHORTER than the data rows (a trailing column with no header
     * — common in RU exports). Bounding the mapping by the header's width silently dropped exactly
     * those columns: the master picked «Комментарий» and nothing arrived, with no error anywhere.
     */
    @Test
    fun `explicit mapping reaches a column that has no header cell`() {
        val csv = "Имя;Телефон\nАнна;+79001112233;важная заметка"
        val res = parser.parse(
            csv.toByteArray(),
            ImportMapping(columns = mapOf(0 to ImportColumn.NAME, 1 to ImportColumn.PHONE, 2 to ImportColumn.NOTE)),
        )
        assertTrue(res.mappedColumns.contains("NOTE"), "unheadered column must still be mappable")
        assertEquals("важная заметка", res.rows[0].note)
    }

    // ───────────────── Phase 2: the rest of the client card ─────────────────

    @Test
    fun `composes one name from Фамилия Имя Отчество (Арника layout)`() {
        val res = parse("Фамилия;Имя;Отчество;Телефон\nСмирнова;Ольга;Сергеевна;+79001112233")
        assertEquals("Смирнова Ольга Сергеевна", res.rows[0].name)
    }

    @Test
    fun `a surname alone still identifies a client`() {
        // Арника rows can carry only Фамилия; that person is recognisable to the master.
        val res = parse("Фамилия;Комментарий\nСмирнова;тест")
        assertTrue(res.rows[0].usable)
        assertEquals("Смирнова", res.rows[0].name)
    }

    @Test
    fun `parses gender, discount, card and a second phone`() {
        val res = parse(
            "Имя;Телефон;Пол;Скидка;№ Карты;Дополнительный телефон\n" +
                "Ольга;+79001112233;Жен;15%;A-0042;8 (900) 555-66-77",
        )
        val r = res.rows[0]
        assertEquals(ClientGender.FEMALE, r.gender)
        assertEquals(15, r.discountPercent)
        assertEquals("A-0042", r.cardNumber)
        assertEquals("+79005556677", r.phoneExtraE164)
        assertFalse(r.degraded)
    }

    @Test
    fun `parses the vendor gender spellings`() {
        assertEquals(ClientGender.MALE, ClientGender.parse("М"))
        assertEquals(ClientGender.MALE, ClientGender.parse("Муж"))
        assertEquals(ClientGender.MALE, ClientGender.parse("male"))
        assertEquals(ClientGender.MALE, ClientGender.parse("1"))
        assertEquals(ClientGender.FEMALE, ClientGender.parse("Ж"))
        assertEquals(ClientGender.FEMALE, ClientGender.parse("Female"))
        assertEquals(ClientGender.FEMALE, ClientGender.parse("2"))
        assertNull(ClientGender.parse("неизвестно"))
        assertNull(ClientGender.parse(""))
    }

    @Test
    fun `an out-of-range discount is refused, not clamped`() {
        // A mis-mapped column (e.g. «Сумма») must not silently become a 100% discount.
        val res = parse("Имя;Телефон;Скидка\nОльга;+79001112233;15000")
        assertNull(res.rows[0].discountPercent)
        assertTrue(res.rows[0].degraded)
        assertTrue(res.rows[0].issues.any { it.contains("Скидка") })
    }

    @Test
    fun `splits a tag cell on the vendor separators but keeps a slash inside a category name`() {
        // Separators INSIDE the cell must differ from the file's own delimiter — a ';'-delimited
        // file cannot carry an unquoted ';' in a value. '/' is NOT a separator: «мани/педи» and
        // «мужская стрижка/борода» are single categories in this market.
        val res = parse("Имя;Телефон;Категории\nОльга;+79001112233;VIP, ногти|мани/педи")
        assertEquals(listOf("VIP", "ногти", "мани/педи"), res.rows[0].tags)
    }

    /**
     * Regression: legacy Google Contacts ships «Name» (full display name) AND «Family Name», and some
     * RU exports ship «ФИО» AND «Фамилия». Joining the mapped name columns blindly produced
     * «Иванов Иван Иванов» on every row of such a file — silently, with no issue reported.
     */
    @Test
    fun `a file carrying both a full name and a separate surname does not duplicate the surname`() {
        val res = parse("Name,Family Name,Phone\nИван Иванов,Иванов,+79001112233")
        assertEquals("Иванов Иван", res.rows[0].name)
    }

    @Test
    fun `a tag longer than the DB limit is truncated, not rejected by the database`() {
        // master_tags_name_check caps names at 30 chars; commit() is one transaction, so an oversize
        // tag would fail the INSERT and discard the entire import.
        val long = "к".repeat(60)
        val res = parse("Имя;Телефон;Категории\nОльга;+79001112233;$long")
        assertEquals(1, res.rows[0].tags.size)
        assertTrue(res.rows[0].tags[0].length <= 30, "tag len=${res.rows[0].tags[0].length}")
    }

    @Test
    fun `a bad second phone degrades only that field`() {
        val res = parse("Имя;Телефон;Дополнительный телефон\nОльга;+79001112233;не-номер")
        assertEquals("+79001112233", res.rows[0].phoneE164) // primary intact
        assertNull(res.rows[0].phoneExtraE164)
        assertTrue(res.rows[0].degraded)
        assertTrue(res.rows[0].usable)
    }

    @Test
    fun `a year-less birthday is reported as such instead of being invented`() {
        // Google exports `--MM-DD`; fabricating a year would show up in the CRM as fact.
        val res = parse("Имя;Телефон;Дата рождения\nОльга;+79001112233;--07-04")
        assertNull(res.rows[0].birthday)
        assertTrue(res.rows[0].issues.any { it.contains("без года") }, "issues: ${res.rows[0].issues}")
    }

    /**
     * Regression: ClientNoteService refuses a future birthday, and commit() is ONE transaction — so a
     * single mis-mapped column («Дата следующей записи» pointed at ДР) used to abort the entire
     * import with a message that named no row. It must degrade that row instead.
     */
    @Test
    fun `a birthday in the future degrades the row instead of poisoning the whole import`() {
        val res = parse("Имя;Телефон;Дата рождения\nОльга;+79001112233;04.07.2099")
        val r = res.rows[0]
        assertNull(r.birthday)
        assertTrue(r.degraded)
        assertTrue(r.usable) // the client still imports
        assertTrue(r.issues.any { it.contains("в будущем") }, "issues: ${r.issues}")
    }

    @Test
    fun `reads a Google Contacts export with paired Label-Value columns`() {
        val res = parse(
            "First Name,Last Name,Phone 1 - Label,Phone 1 - Value,Phone 2 - Label,Phone 2 - Value,E-mail 1 - Value,Notes\n" +
                "Ольга,Смирнова,Mobile,+79001112233,Home,+74951234567,olga@example.com,любит чай",
        )
        val r = res.rows[0]
        assertEquals("Смирнова Ольга", r.name)
        assertEquals("+79001112233", r.phoneE164) // the FIRST pair wins, and the Label column is not it
        assertEquals("olga@example.com", r.email)
        assertEquals("любит чай", r.note)
    }

    @Test
    fun `parses a per-visit history row (service + date + price)`() {
        val res = parse("Телефон;Дата визита;Услуга;Сумма\n+79001112233;15.03.2026;Стрижка и укладка;2500")
        val r = res.rows[0]
        assertEquals("+79001112233", r.phoneE164)
        assertEquals(LocalDate.of(2026, 3, 15), r.lastVisitAt)
        assertEquals("Стрижка и укладка", r.serviceName)
        assertEquals(250_000L, r.spendKopecks)
    }

    @Test
    fun `grid exposes the raw first rows for the mapping UI`() {
        val grid = parser.grid("Отчёт\nИмя;Телефон\nАнна;+79001234567".toByteArray())
        assertEquals(3, grid.size)
        assertEquals(listOf("Имя", "Телефон"), grid[1])
    }

    @Test
    fun `handles quoted fields with embedded delimiter and newline`() {
        val res = parse("name,note\n\"Петров, Иван\",\"строка1\nстрока2\"")
        assertEquals("Петров, Иван", res.rows[0].name)
        assertNotNull(res.rows[0].note)
        assertTrue(res.rows[0].note!!.contains("строка2"))
    }
}
