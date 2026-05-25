package com.qleex.auth.sender

/**
 * Backend-side phone masking for audit metadata, SMS body text, and any
 * UI render where over-the-shoulder leak is a concern. Mirrors the email
 * surface's `EmailIdentifierMasker` for symmetry.
 *
 * Strategy: reveal-last-2, format-agnostic. Format `"+X *** *** ** YY"`.
 * ASCII `*` (not bullet glyph `•`) so SMS GSM-7 charset doesn't have to
 * switch to UCS-2 (which would halve segment length and double cost).
 *
 * Frontend uses a separate `maskPhone` in `lib/identifier-mask.ts` with
 * bullet glyphs — those are UI-only and cost nothing in the browser.
 *
 * Note: this is a pure function with no service dependencies. Lives in
 * the `auth.sender` package next to the entities/services that use it,
 * but `internal` keeps it scoped — keeps the module API surface tight.
 */
internal object PhoneIdentifierMasker {
    fun mask(phone: String): String {
        val digits = phone.filter { it.isDigit() }
        if (digits.length < 4) return "***"
        val country = digits.first()
        val last2 = digits.takeLast(2)
        return "+$country *** *** ** $last2"
    }
}
