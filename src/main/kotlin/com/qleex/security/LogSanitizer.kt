package com.qleex.security

/**
 * Log sanitization utilities. Use when logging strings that may contain OTP codes.
 *
 * SECURITY POLICY — Never log raw:
 *   - initData / receivedHash (Telegram TMA)
 *   - Authorization / Bearer tokens
 *   - accessToken / refreshToken
 *   - Raw OTP codes
 * Allowed: resolvedContext (CLIENT/MASTER), request IDs, HTTP status codes,
 * derived booleans, message lengths.
 */
object LogSanitizer {

    // Masks digit sequences that follow OTP keyword indicators.
    // Best-effort: covers "Qleex: код 123456", "code: 1234", "otp 999999".
    // Does NOT mask all 6-digit numbers to avoid false positives.
    private val OTP_PATTERN = Regex("""(?i)(code|otp|код)[:\s]+(\d{4,8})""")

    fun maskOtp(text: String): String =
        OTP_PATTERN.replace(text) { mr -> "${mr.groupValues[1]} ******" }
}
