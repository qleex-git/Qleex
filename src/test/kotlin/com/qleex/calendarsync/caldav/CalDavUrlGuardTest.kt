package com.qleex.calendarsync.caldav

import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CalDavUrlGuardTest {

    @Test
    fun `rejects non-https schemes`() {
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("http://example.com/cal/") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("ftp://example.com/cal/") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("file:///etc/passwd") }
    }

    @Test
    fun `rejects credentials embedded in the URL`() {
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https://user:pass@8.8.8.8/cal/") }
    }

    @Test
    fun `rejects blank and malformed input`() {
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate(null) }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("not a url") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https:///nohost") }
    }

    @Test
    fun `blocks loopback and localhost (SSRF)`() {
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https://127.0.0.1/cal/") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https://localhost/cal/") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https://[::1]/cal/") }
    }

    @Test
    fun `blocks cloud metadata + private + link-local ranges (SSRF)`() {
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https://169.254.169.254/latest/meta-data/") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https://10.0.0.1/cal/") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https://192.168.1.10/cal/") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https://172.16.5.5/cal/") }
        assertThrows<BusinessRuleException> { CalDavUrlGuard.validate("https://0.0.0.0/cal/") }
    }

    @Test
    fun `allows a public https host`() {
        // 8.8.8.8 is a public literal → no DNS lookup, not reserved → accepted.
        assertDoesNotThrow { CalDavUrlGuard.validate("https://8.8.8.8/calendars/events/") }
    }

    @Test
    fun `returns the normalised host of a valid URL (used to pin PII locality)`() {
        // Public IP literal → no DNS lookup; validate returns the host the connect path pins on.
        assertEquals("8.8.8.8", CalDavUrlGuard.validate("https://8.8.8.8/calendars/events/"))
    }
}
