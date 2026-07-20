package com.qleex.clientnotes.importing

import com.qleex.clientnotes.importing.dto.ImportMapping
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.common.exception.BusinessRuleException
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets

/**
 * T1.2 — routes an uploaded client file to the right parser by sniffing its CONTENT (not the
 * filename, which a client controls and can lie about): a vCard (`BEGIN:VCARD`) → [VCardClientParser];
 * a ZIP/OOXML container (xlsx) → [XlsxClientParser]; otherwise → [CsvClientParser]. Returns the common
 * [CsvParseResult] so the preview / commit / revert flow stays format-agnostic.
 */
@Component
class ClientFileParser(
    private val csvClientParser: CsvClientParser,
    private val vCardClientParser: VCardClientParser,
    private val xlsxClientParser: XlsxClientParser,
) {
    /**
     * [mapping] is the master's explicit reading of the file (sheet / header row / columns) from the
     * `/inspect` step; `null` means "guess everything". vCard has no columns to map, so a mapping is
     * accepted and ignored there rather than rejected — the wizard skips the mapping step for it.
     */
    fun parse(bytes: ByteArray, mapping: ImportMapping? = null): CsvParseResult {
        if (bytes.isEmpty()) throw BusinessRuleException("Файл пуст")
        return when {
            isExcel(bytes) -> xlsxClientParser.parse(bytes, mapping)
            isVCard(bytes) -> vCardClientParser.parse(bytes)
            else -> csvClientParser.parse(bytes, mapping)
        }
    }

    fun detectFormat(bytes: ByteArray): ImportSource {
        if (bytes.isEmpty()) throw BusinessRuleException("Файл пуст")
        return when {
            isExcel(bytes) -> xlsxClientParser.formatOf(bytes)
            isVCard(bytes) -> ImportSource.VCARD
            else -> ImportSource.CSV
        }
    }

    /**
     * Both Excel containers. `.xlsx` is OOXML — a ZIP, magic "PK\x03\x04". `.xls` is the older OLE2
     * compound file, magic "D0CF11E0A1B11AE1"; without this branch it fell through to the CSV parser,
     * which read the binary as text and answered "не распознаны колонки". The file the master is most
     * likely to have is exactly that one: Арника publishes its template only as `.xls`, and the UI has
     * been advertising `.xls` support all along.
     */
    private fun isExcel(b: ByteArray): Boolean = isZip(b) || isOle2(b)

    private fun isZip(b: ByteArray): Boolean =
        b.size >= 4 && b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() && b[2] == 0x03.toByte() && b[3] == 0x04.toByte()

    private fun isOle2(b: ByteArray): Boolean =
        b.size >= OLE2_MAGIC.size && OLE2_MAGIC.indices.all { b[it] == OLE2_MAGIC[it] }

    private companion object {
        val OLE2_MAGIC = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
        )
    }

    private fun isVCard(b: ByteArray): Boolean {
        val start = if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) 3 else 0
        val head = String(b, start, minOf(64, b.size - start), StandardCharsets.UTF_8).trimStart()
        return head.startsWith("BEGIN:VCARD", ignoreCase = true)
    }
}
