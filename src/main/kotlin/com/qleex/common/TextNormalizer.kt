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
}
