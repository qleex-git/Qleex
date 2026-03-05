package com.qleex.auth.sender

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SenderPropertiesTest {

    @Test
    fun `default values are sane`() {
        val props = SenderProperties()

        assertFalse(props.telegramGateway.enabled)
        assertFalse(props.smsRu.enabled)
        assertEquals("noreply@qleex.com", props.smtp.fromAddress)
        assertEquals("Qleex", props.smtp.fromName)
    }

    @Test
    fun `fallback mode default is AFTER_DELAY`() {
        val props = SenderProperties()
        assertEquals(SenderProperties.FallbackMode.AFTER_DELAY, props.telegramGateway.fallbackMode)
    }

    @Test
    fun `all fallback modes exist`() {
        val modes = SenderProperties.FallbackMode.entries
        assertEquals(3, modes.size)
        assertTrue(modes.map { it.name }.containsAll(listOf("DISABLED", "ON_ERROR", "AFTER_DELAY")))
    }
}
