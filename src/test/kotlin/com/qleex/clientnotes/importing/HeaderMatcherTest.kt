package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.enums.ImportColumn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HeaderMatcherTest {

    @Test
    fun `matches RU and EN headers case- and punctuation-insensitively`() {
        assertEquals(ImportColumn.PHONE, HeaderMatcher.match("  Моб. Телефон  "))
        assertEquals(ImportColumn.EMAIL, HeaderMatcher.match("E-MAIL"))
        assertEquals(ImportColumn.BIRTHDAY, HeaderMatcher.match("Date of birth"))
        assertEquals(ImportColumn.SPEND, HeaderMatcher.match("Сумма продаж"))
        assertNull(HeaderMatcher.match("Штрихкод"))
        assertNull(HeaderMatcher.match(null))
    }

    @Test
    fun `detects a header row below a 1C-style title block`() {
        // 1С «Вывести список…» writes the report title above the table, so the header is NOT row 0.
        val grid = listOf(
            listOf("Список клиентов", "", ""),
            listOf("за период 01.01.2026 — 01.07.2026", "", ""),
            listOf("Наименование", "Телефон", "Комментарий"),
            listOf("Анна Петрова", "+79001234567", "стрижка"),
        )
        assertEquals(2, HeaderMatcher.detectHeaderRow(grid))
    }

    @Test
    fun `falls back to row 0 when nothing looks like a header`() {
        val grid = listOf(listOf("аа", "бб"), listOf("вв", "гг"))
        assertEquals(0, HeaderMatcher.detectHeaderRow(grid))
    }

    @Test
    fun `never picks a header row that has no data under it`() {
        // A trailing legend row scores well but importing from it would yield zero clients.
        val grid = listOf(
            listOf("Имя", "Телефон"),
            listOf("Анна", "+79001234567"),
            listOf("Имя", "Телефон"), // legend repeated at the bottom, nothing below
        )
        assertEquals(0, HeaderMatcher.detectHeaderRow(grid))
    }

    @Test
    fun `header candidates are ordered best-first and exclude zero-score rows`() {
        val grid = listOf(
            listOf("Отчёт", "", ""),
            listOf("Имя", "неизвестно", "непонятно"), // score 1
            listOf("Имя", "Телефон", "Email"), // score 3
            listOf("Анна", "+79001234567", "a@b.co"),
        )
        val candidates = HeaderMatcher.headerRowCandidates(grid)
        assertEquals(listOf(2, 1), candidates)
        assertTrue(0 !in candidates)
    }
}
