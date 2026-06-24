package com.qleex.clientnotes.importing

import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.clientnotes.importing.dto.ParsedClientRow
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import ezvcard.Ezvcard
import org.springframework.stereotype.Component
import java.nio.charset.StandardCharsets

/**
 * T1.2 — parses a .vcf (vCard) export — a phone address-book / contacts export — into
 * [ParsedClientRow]s, reusing the same per-row degrade and the CSV size/row caps. vCard is plain
 * text (no zip / XXE attack surface, unlike xlsx). One vCard = one row: FN→name, first TEL→phone
 * (degrades to name-only on a bad number), first EMAIL→email. Birthday/notes are not mapped — the
 * vCard date representation is format-variant and name+phone+email is the contact core.
 */
@Component
class VCardClientParser {

    fun parse(bytes: ByteArray): CsvParseResult {
        if (bytes.isEmpty()) throw BusinessRuleException("Файл пуст")
        if (bytes.size > CsvClientParser.MAX_FILE_BYTES) {
            throw BusinessRuleException("Файл слишком большой (макс ${CsvClientParser.MAX_FILE_BYTES / 1024 / 1024} МБ)")
        }

        // Bound heap BEFORE parsing: Ezvcard.parse(...).all() eagerly materialises EVERY vCard in the
        // input into objects. A file of maximally-small records (BEGIN:VCARD\r\nEND:VCARD ≈ 26 bytes)
        // within the 5 MB size cap is still ~200k objects. Keep only the first MAX_ROWS+1 blocks so the
        // parser never builds more (the +1 lets the row loop below still detect/flag truncation).
        val text = capVCardBlocks(String(stripBom(bytes), StandardCharsets.UTF_8), CsvClientParser.MAX_ROWS + 1)
        val cards = try {
            Ezvcard.parse(text).all()
        } catch (_: Exception) {
            throw BusinessRuleException("Не удалось разобрать vCard-файл")
        }
        if (cards.isEmpty()) throw BusinessRuleException("В файле нет контактов (vCard)")

        val rows = ArrayList<ParsedClientRow>()
        var nonBlank = 0
        var truncated = false

        cards.forEachIndexed { idx, card ->
            val rawName = card.formattedName?.value
            val rawPhone = card.telephoneNumbers.firstOrNull()?.text
            val rawEmail = card.emails.firstOrNull()?.value
            if (rawName.isNullOrBlank() && rawPhone.isNullOrBlank() && rawEmail.isNullOrBlank()) return@forEachIndexed
            nonBlank++
            if (rows.size >= CsvClientParser.MAX_ROWS) {
                truncated = true
                return@forEachIndexed
            }

            val issues = mutableListOf<String>()
            var degraded = false
            val name = TextNormalizer.normalizeOrNull(rawName, 200)

            var phoneE164: String? = null
            if (!rawPhone.isNullOrBlank()) {
                try {
                    phoneE164 = PhoneNormalizer.normalize(rawPhone)
                } catch (_: BusinessRuleException) {
                    degraded = true
                    issues.add("Телефон «$rawPhone» не распознан — сохранено только имя")
                }
            }

            var email: String? = null
            if (!rawEmail.isNullOrBlank()) {
                try {
                    email = EmailNormalizer.normalize(rawEmail)
                } catch (_: BusinessRuleException) {
                    degraded = true
                    issues.add("Email «$rawEmail» не распознан")
                }
            }

            val usable = !name.isNullOrBlank() || phoneE164 != null
            if (!usable) issues.add("Нет имени и телефона — контакт будет пропущен")

            rows.add(
                ParsedClientRow(
                    rowNumber = idx + 1, name = name, phoneRaw = rawPhone?.take(40), phoneE164 = phoneE164,
                    email = email, birthday = null, note = null, degraded = degraded, issues = issues.toList(),
                ),
            )
        }
        return CsvParseResult(
            rows = rows, totalRows = nonBlank, truncated = truncated, mappedColumns = setOf("VCARD"),
            format = com.qleex.clientnotes.importing.enums.ImportSource.VCARD,
        )
    }

    /**
     * Truncate the raw vCard text to at most [maxBlocks] `BEGIN:VCARD` blocks, cutting before the block
     * that would exceed the cap (a clean block boundary, so the kept blocks parse intact). Prevents
     * ez-vcard from eagerly building unbounded objects from a tiny-record flood. Returns the input
     * unchanged when it has [maxBlocks] or fewer blocks.
     */
    private fun capVCardBlocks(text: String, maxBlocks: Int): String {
        val marker = "BEGIN:VCARD"
        var idx = 0
        var seen = 0
        while (seen < maxBlocks) {
            val next = text.indexOf(marker, idx, ignoreCase = true)
            if (next < 0) return text // fewer than maxBlocks blocks — keep everything
            idx = next + marker.length
            seen++
        }
        val cut = text.indexOf(marker, idx, ignoreCase = true)
        return if (cut < 0) text else text.substring(0, cut)
    }

    private fun stripBom(bytes: ByteArray): ByteArray =
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            bytes.copyOfRange(3, bytes.size)
        } else {
            bytes
        }
}
