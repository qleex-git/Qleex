package com.qleex.clientnotes.importing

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
    fun parse(bytes: ByteArray): CsvParseResult {
        if (bytes.isEmpty()) throw BusinessRuleException("Файл пуст")
        return when {
            isZip(bytes) -> xlsxClientParser.parse(bytes)
            isVCard(bytes) -> vCardClientParser.parse(bytes)
            else -> csvClientParser.parse(bytes)
        }
    }

    // OOXML/xlsx is a ZIP — local-file-header magic "PK\x03\x04".
    private fun isZip(b: ByteArray): Boolean =
        b.size >= 4 && b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() && b[2] == 0x03.toByte() && b[3] == 0x04.toByte()

    private fun isVCard(b: ByteArray): Boolean {
        val start = if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) 3 else 0
        val head = String(b, start, minOf(64, b.size - start), StandardCharsets.UTF_8).trimStart()
        return head.startsWith("BEGIN:VCARD", ignoreCase = true)
    }
}
