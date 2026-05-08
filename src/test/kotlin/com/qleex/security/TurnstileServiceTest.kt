package com.qleex.security

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class TurnstileServiceTest {

    private lateinit var meterRegistry: SimpleMeterRegistry

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
    }

    private fun service(enabled: Boolean, secretKey: String = "secret", verifyUrl: String = "http://localhost/verify"): TurnstileService {
        val props = TurnstileProperties(enabled = enabled, secretKey = secretKey, verifyUrl = verifyUrl)
        return TurnstileService(props, meterRegistry)
    }

    private fun count(result: String): Double =
        meterRegistry.counter("turnstile.verify", "result", result).count()

    @Test
    fun `verify returns true when disabled and increments disabled metric`() {
        val service = service(enabled = false, secretKey = "")

        assertTrue(service.verify(null, null))
        assertTrue(service.verify("some-token", "127.0.0.1"))

        assertEquals(2.0, count("disabled"))
    }

    @Test
    fun `verify returns false when enabled and token is null`() {
        val service = service(enabled = true)

        assertFalse(service.verify(null, "127.0.0.1"))

        assertEquals(1.0, count("missing_token"))
    }

    @Test
    fun `verify returns false when enabled and token is blank`() {
        val service = service(enabled = true)

        assertFalse(service.verify("", "127.0.0.1"))
        assertFalse(service.verify("  ", "127.0.0.1"))

        assertEquals(2.0, count("missing_token"))
    }

    @Test
    fun `verify returns false when enabled and API call fails`() {
        // Unreachable port → transport error → 'error' result + fail-closed.
        val service = service(enabled = true, verifyUrl = "http://localhost:1/nonexistent")

        assertFalse(service.verify("some-token", "127.0.0.1"))
        assertEquals(1.0, count("error"))
    }
}
