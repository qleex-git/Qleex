package com.qleex.clientnotes.importing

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

    @Test
    fun `handles quoted fields with embedded delimiter and newline`() {
        val res = parse("name,note\n\"Петров, Иван\",\"строка1\nстрока2\"")
        assertEquals("Петров, Иван", res.rows[0].name)
        assertNotNull(res.rows[0].note)
        assertTrue(res.rows[0].note!!.contains("строка2"))
    }
}
