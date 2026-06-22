package com.qleex.common

/**
 * Safe CSV field building: OWASP "CSV / formula injection" neutralization + RFC-4180-style quoting.
 *
 * A spreadsheet (Excel / LibreOffice / Google Sheets) evaluates a cell whose first character is one
 * of `= + - @` (or a leading TAB / CR that resolves to a formula) — and it does so EVEN WHEN THE
 * FIELD IS QUOTED. So quoting alone does not stop the attack: a client/master-controlled value such
 * as `=HYPERLINK("http://evil","click")` or `=cmd|'/c calc'!A1` runs when the recipient opens the
 * export. The mitigation is to NEUTRALIZE the cell (prefix a single apostrophe → the spreadsheet
 * treats the whole cell as literal text) and only then apply normal quoting.
 *
 * Use [field] for EVERY cell built from user-/client-/master-controlled text in any CSV export
 * (`ClientExportService`, `SalonClientExportService`, `payments.CsvExportService`,
 * `AdminSalonExportController`). Non-negative numeric, date, and enum cells are safe to pass through
 * too — they never begin with a trigger char. NOTE: a NEGATIVE number like `-5` WOULD be neutralized
 * to `'-5` (rendered as text, not summable in a spreadsheet); current callers only emit non-negative
 * money/counts, so this is not an issue today — keep numeric columns non-negative or format them
 * outside [field] if that ever changes.
 *
 * See: https://owasp.org/www-community/attacks/CSV_Injection
 */
object CsvSanitizer {
    private val FORMULA_TRIGGERS = setOf('=', '+', '-', '@', '\t', '\r')

    /**
     * Returns [value] neutralized against formula injection and escaped for [delimiter]-separated CSV.
     * Null becomes an empty field.
     */
    fun field(value: String?, delimiter: Char = ';'): String {
        var v = value ?: ""
        if (v.isNotEmpty() && v[0] in FORMULA_TRIGGERS) {
            v = "'$v" // leading apostrophe → spreadsheet renders the cell as literal text, not a formula
        }
        val mustQuote = v.any { it == delimiter || it == '"' || it == '\n' || it == '\r' }
        return if (mustQuote) "\"" + v.replace("\"", "\"\"") + "\"" else v
    }
}
