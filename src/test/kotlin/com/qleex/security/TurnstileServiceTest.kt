package com.qleex.security

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TurnstileServiceTest {

    @Test
    fun `verify returns true when disabled`() {
        val service = TurnstileService(enabled = false, secretKey = "", verifyUrl = "")

        assertTrue(service.verify(null, null))
        assertTrue(service.verify("some-token", "127.0.0.1"))
    }

    @Test
    fun `verify returns false when enabled and token is null`() {
        val service = TurnstileService(enabled = true, secretKey = "secret", verifyUrl = "http://localhost/verify")

        assertFalse(service.verify(null, "127.0.0.1"))
    }

    @Test
    fun `verify returns false when enabled and token is blank`() {
        val service = TurnstileService(enabled = true, secretKey = "secret", verifyUrl = "http://localhost/verify")

        assertFalse(service.verify("", "127.0.0.1"))
        assertFalse(service.verify("  ", "127.0.0.1"))
    }

    @Test
    fun `verify returns false when enabled and API call fails`() {
        val service = TurnstileService(
            enabled = true,
            secretKey = "secret",
            verifyUrl = "http://localhost:1/nonexistent",
        )

        assertFalse(service.verify("some-token", "127.0.0.1"))
    }
}
