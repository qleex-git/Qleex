package com.qleex.common

object TextNormalizer {
    /** Trim, collapse whitespace, blank → null */
    fun normalizeOrNull(text: String?, maxLength: Int = Int.MAX_VALUE): String? {
        if (text.isNullOrBlank()) return null
        val trimmed = text.trim().replace(Regex("\\s+"), " ")
        return if (trimmed.length > maxLength) trimmed.take(maxLength) else trimmed
    }

    /** Strip leading @ from social handles */
    fun normalizeSocialHandle(handle: String?): String? {
        if (handle.isNullOrBlank()) return null
        return handle.trim().removePrefix("@").ifBlank { null }
    }

    /**
     * Escape PostgreSQL LIKE wildcards in a user-supplied search term so a literal `%` / `_` (or
     * `\`) typed by the user matches itself instead of acting as a wildcard. Pairs with
     * PostgreSQL's DEFAULT LIKE escape char (backslash), so callers need NO explicit `ESCAPE`
     * clause. Escape the backslash first so the replacements don't compound.
     */
    fun escapeLike(term: String): String =
        term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
}
