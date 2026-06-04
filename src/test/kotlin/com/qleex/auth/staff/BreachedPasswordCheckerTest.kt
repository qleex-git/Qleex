package com.qleex.auth.staff

import com.qleex.auth.StaffAuthProperties
import com.qleex.common.exception.BusinessRuleException
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class BreachedPasswordCheckerTest {

    private fun checker(enabled: Boolean, fetcher: (String) -> String?): BreachedPasswordChecker {
        val c = BreachedPasswordChecker(
            StaffAuthProperties(breachCheckEnabled = enabled),
            SimpleMeterRegistry(),
            "https://example.test/range/",
        )
        c.rangeFetcher = fetcher
        return c
    }

    @Test
    fun `sha1Hex matches the known HIBP vector for 'password'`() {
        // SHA-1("password") = 5BAA61E4C9B93F3F0682250B6CF8331B7EE68FD8
        assertEquals("5BAA61E4C9B93F3F0682250B6CF8331B7EE68FD8", BreachedPasswordChecker.sha1Hex("password"))
    }

    @Test
    fun `isBreached matches the suffix case-insensitively`() {
        val body = "1E4C9B93F3F0682250B6CF8331B7EE68FD8:99\nDEADBEEF:1"
        assertTrue(BreachedPasswordChecker.isBreached(body, "1e4c9b93f3f0682250b6cf8331b7ee68fd8"))
        assertFalse(BreachedPasswordChecker.isBreached(body, "0000000000000000000000000000000000000000"))
    }

    @Test
    fun `disabled — never calls the API and never throws`() {
        var called = false
        val c = checker(enabled = false) { called = true; "x" }
        assertDoesNotThrow { c.check("password") }
        assertFalse(called)
    }

    @Test
    fun `enabled + breached — throws`() {
        // Return the real suffix of SHA-1("password") so the match fires.
        val suffix = BreachedPasswordChecker.sha1Hex("password").drop(5)
        val c = checker(enabled = true) { "$suffix:42" }
        assertThrows<BusinessRuleException> { c.check("password") }
    }

    @Test
    fun `enabled + not breached — passes`() {
        val c = checker(enabled = true) { "0000000000000000000000000000000000000:1" }
        assertDoesNotThrow { c.check("password") }
    }

    @Test
    fun `enabled + API error — fails OPEN (no throw)`() {
        val c = checker(enabled = true) { throw RuntimeException("HIBP down") }
        assertDoesNotThrow { c.check("password") }
    }
}
