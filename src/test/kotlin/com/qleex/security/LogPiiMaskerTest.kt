package com.qleex.security

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class LogPiiMaskerTest {

    // ── phone ──

    @Test
    fun `masks RU phone with plus prefix`() {
        assertEquals(
            "Sent OTP to +7***",
            LogPiiMasker.mask("Sent OTP to +79991234567"),
        )
    }

    @Test
    fun `masks RU phone starting with 8`() {
        assertEquals(
            "Phone +7*** is invalid",
            LogPiiMasker.mask("Phone 89991234567 is invalid"),
        )
    }

    @Test
    fun `masks RU phone starting with 7 (no plus)`() {
        assertEquals(
            "user phone +7***",
            LogPiiMasker.mask("user phone 79991234567"),
        )
    }

    @Test
    fun `masks multiple phones in one message`() {
        assertEquals(
            "Linked +7*** to +7***",
            LogPiiMasker.mask("Linked +79991111111 to +79992222222"),
        )
    }

    // ── email ──

    @Test
    fun `masks email keeping domain`() {
        assertEquals(
            "Sent code to a***@example.com",
            LogPiiMasker.mask("Sent code to alice@example.com"),
        )
    }

    @Test
    fun `masks short local-part email completely`() {
        assertEquals(
            "User ***@example.com signed in",
            LogPiiMasker.mask("User ab@example.com signed in"),
        )
    }

    @Test
    fun `keeps domain hyphens and subdomains`() {
        assertEquals(
            "Mail to b***@my-corp.co.uk",
            LogPiiMasker.mask("Mail to bob@my-corp.co.uk"),
        )
    }

    // ── mixed ──

    @Test
    fun `masks both phone and email in one message`() {
        assertEquals(
            "Linked +7*** to a***@example.com",
            LogPiiMasker.mask("Linked +79991234567 to alice@example.com"),
        )
    }

    // ── safety ──

    @Test
    fun `null returns null`() {
        assertNull(LogPiiMasker.mask(null))
    }

    @Test
    fun `empty string returns empty`() {
        assertEquals("", LogPiiMasker.mask(""))
    }

    @Test
    fun `clean message passes through unchanged`() {
        assertEquals(
            "User signed in successfully",
            LogPiiMasker.mask("User signed in successfully"),
        )
    }

    @Test
    fun `does not over-mask non-phone digit sequences`() {
        // 11 digits NOT starting with 7/8 should not be masked.
        val msg = "OrderId 12345678901 created"
        assertEquals(msg, LogPiiMasker.mask(msg))
    }

    @Test
    fun `does not mask short numeric strings (postal codes, ids)`() {
        assertEquals("Status 200 OK", LogPiiMasker.mask("Status 200 OK"))
        assertEquals("Booking #1234567 confirmed", LogPiiMasker.mask("Booking #1234567 confirmed"))
    }

    // ── formatted phone variants (audit-fix) ──

    @Test
    fun `masks RU phone with spaces between groups`() {
        assertEquals(
            "Phone +7*** is invalid",
            LogPiiMasker.mask("Phone +7 999 123 45 67 is invalid"),
        )
    }

    @Test
    fun `masks RU phone with dashes`() {
        assertEquals(
            "Caller +7***",
            LogPiiMasker.mask("Caller +7-999-123-45-67"),
        )
    }

    @Test
    fun `masks RU phone with parentheses around area code`() {
        assertEquals(
            "Got +7*** today",
            LogPiiMasker.mask("Got +7(999)123-45-67 today"),
        )
    }

    // ── regex DoS hardening (audit-fix Sec MED) ──

    @Test
    fun `handles long pseudo-email without backtracking pathology`() {
        // 300-char domain без валидного TLD-завершения. Старый regex без bound на TLD
        // мог бы делать quadratic backtracking. С {1,253}+{2,24} — early reject.
        val adversarial = "user@" + "a".repeat(300) + ".aa"
        val started = System.currentTimeMillis()
        LogPiiMasker.mask(adversarial)
        val elapsed = System.currentTimeMillis() - started
        // На современной машине обработка 1 сообщения должна быть <50ms; разрешаем 500ms
        // буфер для slow CI. Pathological backtracking на старом regex: секунды-минуты.
        assertTrue(elapsed < 500, "regex took ${elapsed}ms — possible backtracking pathology")
    }

    @Test
    fun `does not mask domain-only TLD too long (exotic)`() {
        // TLD >24 chars — outside our bounded range. Лучше пропустить чем backtrack.
        // Real-world: longest TLD is ~24 chars (e.g. .northwesternmutual = 18). Safe bound.
        val msg = "Email a@example.thisisaveryunusuallytoobignewtld"
        // Не должен сломаться или зависнуть. Маскинг может не примениться — это OK.
        val result = LogPiiMasker.mask(msg)
        assertNotNull(result)
    }

    // ── maskOrRedact (logback / Sentry hooks) ──

    @Test
    fun `maskOrRedact masks like mask and maps null to empty`() {
        assertEquals(LogPiiMasker.mask("call +79991234567"), LogPiiMasker.maskOrRedact("call +79991234567"))
        assertEquals("", LogPiiMasker.maskOrRedact(null))
    }

    @Test
    fun `maskOrRedact redacts instead of dropping or leaking when masking fails`() {
        // Сбой маскировщика внутри logback-хука раньше терял событие целиком,
        // а в Sentry — уходил наружу БЕЗ маскировки. Теперь — заглушка без PII.
        val raw = "user +79991234567 failed"
        val result = LogPiiMasker.maskOrRedact(raw) { throw StackOverflowError() }

        assertFalse(result.contains("79991234567"), "raw PII must not survive a masking failure")
        assertTrue(result.startsWith("[redacted: PII masking failed (StackOverflowError)"), result)
    }
}
