package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.enums.ImportColumn
import com.qleex.common.CsvSanitizer
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.IndexedColors
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.springframework.stereotype.Service
import java.io.ByteArrayOutputStream

/**
 * «Скачать шаблон» — the file a master fills in when they have no usable export (a phone book, a
 * hand-kept notebook, or a vendor that only hands over data through support, like DIKIDI).
 *
 * Both market leaders ship a downloadable template, so masters expect one. The headers here are the
 * SAME strings [HeaderMatcher] recognises, which makes the template a self-check: if the round-trip
 * ever breaks, `ImportTemplateServiceTest` fails rather than a master's import silently losing a column.
 *
 * The example row is deliberately realistic (RU phone with `+7`, `ДД.ММ.ГГГГ` dates) — it doubles as
 * the format documentation, since a master reads the sample and not a help page.
 */
@Service
class ImportTemplateService {

    fun csv(): ByteArray {
        val sb = StringBuilder()
        sb.append('﻿') // BOM so RU Excel opens UTF-8 without кракозябры
        sb.appendLine(HEADERS.joinToString(";") { CsvSanitizer.field(it) })
        for (row in EXAMPLE_ROWS) sb.appendLine(row.joinToString(";") { CsvSanitizer.field(it) })
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun xlsx(): ByteArray = XSSFWorkbook().use { wb ->
        val sheet = wb.createSheet("Клиенты")

        val headerStyle = wb.createCellStyle().apply {
            fillForegroundColor = IndexedColors.GREY_25_PERCENT.index
            fillPattern = FillPatternType.SOLID_FOREGROUND
            setFont(wb.createFont().apply { bold = true })
        }
        sheet.createRow(0).also { row ->
            HEADERS.forEachIndexed { i, h ->
                row.createCell(i).apply {
                    setCellValue(h)
                    cellStyle = headerStyle
                }
            }
        }
        EXAMPLE_ROWS.forEachIndexed { r, values ->
            val row = sheet.createRow(r + 1)
            values.forEachIndexed { c, v -> row.createCell(c).setCellValue(v) }
        }
        HEADERS.indices.forEach { sheet.setColumnWidth(it, COLUMN_WIDTH) }

        val help = wb.createSheet("Инструкция")
        HELP_LINES.forEachIndexed { i, line -> help.createRow(i).createCell(0).setCellValue(line) }
        help.setColumnWidth(0, HELP_COLUMN_WIDTH)

        ByteArrayOutputStream().use { out ->
            wb.write(out)
            out.toByteArray()
        }
    }

    companion object {
        const val CSV_FILENAME = "qleex-clients-template.csv"
        const val XLSX_FILENAME = "qleex-clients-template.xlsx"

        /**
         * Column ORDER and example values live together so they can never drift apart — a positional
         * example list silently mis-aligned itself the moment Phase 2 added columns to the enum.
         * Every label here MUST be recognised by [HeaderMatcher] (asserted in the test).
         */
        private val COLUMNS: List<Pair<ImportColumn, Pair<String, String>>> = listOf(
            ImportColumn.LAST_NAME to ("Петрова" to "Смирнова"),
            ImportColumn.NAME to ("Анна" to "Ольга"),
            ImportColumn.MIDDLE_NAME to ("Сергеевна" to ""),
            ImportColumn.PHONE to ("+79001234567" to "+79005556677"),
            ImportColumn.PHONE_EXTRA to ("" to "8 900 111-22-33"),
            ImportColumn.EMAIL to ("anna@example.com" to ""),
            ImportColumn.BIRTHDAY to ("04.07.1990" to ""),
            ImportColumn.GENDER to ("Жен" to "Жен"),
            ImportColumn.DISCOUNT to ("10" to ""),
            ImportColumn.CARD to ("A-0042" to ""),
            ImportColumn.TAGS to ("VIP, окрашивание" to "новый"),
            ImportColumn.NOTE to ("Любит тишину" to "Аллергия на аммиак"),
            ImportColumn.VISIT_DATE to ("15.03.2026" to ""),
            ImportColumn.SPEND to ("15000" to ""),
            ImportColumn.VISITS to ("12" to "3"),
        )

        val HEADERS: List<String> = COLUMNS.map { it.first.label }

        private val EXAMPLE_ROWS: List<List<String>> = listOf(
            COLUMNS.map { it.second.first },
            COLUMNS.map { it.second.second },
        )

        private val HELP_LINES = listOf(
            "Как заполнить шаблон",
            "",
            "1. Обязательна хотя бы одна колонка: «Имя» или «Телефон». Остальные можно оставить пустыми.",
            "2. Телефон — в любом виде: +7 900 123-45-67, 8(900)1234567, 79001234567.",
            "3. Даты — 04.07.1990 или 1990-07-04.",
            "4. Сумма — в рублях, без копеек и знака валюты: 15000.",
            "5. Колонки можно менять местами и переименовывать — на шаге импорта вы сопоставите их вручную.",
            "6. Удалять строку с заголовками не нужно.",
            "",
            "Уже есть выгрузка из YCLIENTS, DIKIDI, Altegio или Арники? Загружайте её как есть —",
            "шаблон нужен только если выгрузки нет.",
        )

        private const val COLUMN_WIDTH = 22 * 256 // POI units: 1/256 of a character width
        private const val HELP_COLUMN_WIDTH = 100 * 256
    }
}
