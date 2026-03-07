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

    // MDC policy:
    // - "requestId" — application-level correlation ID, always sanitized.
    // - Fallback: short UUID if header is blank or strips to empty.
    // - "requestId" is stable; do not rename it in log pipelines.
    //
    // Tracing policy (future):
    // - When W3C traceparent propagation is added, expose traceId as separate MDC key "traceId".
    // - "requestId" and "traceId" are independent; do not conflate them.
    // - Mapping: traceparent.traceId → MDC "traceId", X-Request-Id → MDC "requestId".
    //
    // Allowlist for X-Request-Id / correlation ID values.
    // Allows UUID, W3C trace-id (hex + hyphens), and common vendor formats (Datadog, Jaeger).
    // Strips everything else: \r \n \t ANSI ESC unicode — prevents log injection.
    private val SAFE_REQUEST_ID = Regex("""[^A-Za-z0-9._:-]""")

    fun sanitizeRequestId(value: String): String =
        SAFE_REQUEST_ID.replace(value, "").take(64)
}
