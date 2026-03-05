package com.qleex.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LogSanitizerTest {

    // --- maskOtp ---

    @Test
    fun `maskOtp masks code keyword with digits`() {
        assertEquals("code ******", LogSanitizer.maskOtp("code: 123456"))
    }

    @Test
    fun `maskOtp masks otp keyword`() {
        assertEquals("otp ******", LogSanitizer.maskOtp("otp 999999"))
    }

    @Test
    fun `maskOtp masks Russian keyword`() {
        assertEquals("код ******", LogSanitizer.maskOtp("код: 654321"))
    }

    @Test
    fun `maskOtp is case-insensitive`() {
        assertEquals("CODE ******", LogSanitizer.maskOtp("CODE: 123456"))
    }

    @Test
    fun `maskOtp leaves unrelated text unchanged`() {
        val text = "user logged in from 192.168.1.1"
        assertEquals(text, LogSanitizer.maskOtp(text))
    }

    // --- sanitizeRequestId ---

    @Test
    fun `sanitizeRequestId preserves UUID-style value`() {
        assertEquals("a1b2-c3d4", LogSanitizer.sanitizeRequestId("a1b2-c3d4"))
    }

    @Test
    fun `sanitizeRequestId preserves dot underscore colon hyphen`() {
        assertEquals("a.b_c:d-e", LogSanitizer.sanitizeRequestId("a.b_c:d-e"))
    }

    @Test
    fun `sanitizeRequestId preserves W3C trace context`() {
        val traceId = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        assertEquals(traceId, LogSanitizer.sanitizeRequestId(traceId))
    }

    @Test
    fun `sanitizeRequestId strips CRLF log injection`() {
        assertEquals("evilX-Log:injected", LogSanitizer.sanitizeRequestId("evil\r\nX-Log: injected"))
    }

    @Test
    fun `sanitizeRequestId strips ANSI escape codes`() {
        // ESC (\u001b) and '[' ']' stripped; digits and letters kept
        assertEquals("31mred0m", LogSanitizer.sanitizeRequestId("\u001b[31mred\u001b[0m"))
    }

    @Test
    fun `sanitizeRequestId strips tab and null byte`() {
        assertEquals("ab", LogSanitizer.sanitizeRequestId("a\tb\u0000"))
    }

    @Test
    fun `sanitizeRequestId truncates at 64 chars`() {
        val long = "a".repeat(100)
        assertEquals(64, LogSanitizer.sanitizeRequestId(long).length)
    }

    @Test
    fun `sanitizeRequestId returns empty string for all-invalid input`() {
        assertEquals("", LogSanitizer.sanitizeRequestId("!@#\$%^&*()"))
    }

    @Test
    fun `sanitizeRequestId preserves alphanumeric`() {
        assertEquals("AbCd1234", LogSanitizer.sanitizeRequestId("AbCd1234"))
    }
}
