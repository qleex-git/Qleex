package com.qleex.auth.identity

import com.qleex.users.enums.AuthProvider

/**
 * Backend-side identity-subject masking for audit metadata, lifecycle email
 * subject lines, and UI render where over-the-shoulder leak is a concern.
 * Mirrors [com.qleex.auth.sender.PhoneIdentifierMasker] style for the
 * non-phone providers.
 *
 * Strategy:
 *  - Google sub (21-digit numeric) → `g•••${last4}`
 *  - Apple sub (opaque base64-ish) → `a•••${last4}`
 *  - Telegram numeric chat-id      → `tg•••${last2}` (last-2 only because TG
 *                                     IDs are smaller integers)
 *  - Email / phone — delegated to existing maskers (this class is for OAuth
 *    + TG subs)
 *
 * Pure object — no dependencies, no state. Used both by IdentityManagementService
 * and by audit-log writers that need a quick mask without service plumbing.
 */
internal object OAuthSubjectMasker {

    fun mask(provider: AuthProvider, subject: String): String = when (provider) {
        AuthProvider.GOOGLE -> googleMask(subject)
        AuthProvider.APPLE -> appleMask(subject)
        AuthProvider.TELEGRAM -> telegramMask(subject)
        // EMAIL / PHONE — caller should use the dedicated masker (maskEmail
        // / maskPhone). Stage 4 review K-M3 — return opaque "***" rather
        // than `•••${last4}` which would leak the TLD on an email
        // (`•••.com`) or last 4 digits of a phone. Defensive: bug-tolerant
        // for any future caller that grabs the wrong masker.
        AuthProvider.EMAIL, AuthProvider.PHONE -> "***"
    }

    private fun googleMask(sub: String): String {
        if (sub.length <= 4) return "g•••"
        return "g•••${sub.takeLast(4)}"
    }

    private fun appleMask(sub: String): String {
        if (sub.length <= 4) return "a•••"
        return "a•••${sub.takeLast(4)}"
    }

    private fun telegramMask(sub: String): String {
        if (sub.length <= 2) return "tg•••"
        return "tg•••${sub.takeLast(2)}"
    }
}
