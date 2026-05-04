package com.qleex.bot

import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.github.resilience4j.retry.RetryRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TelegramBotClientTest {

    private fun client(token: String) = TelegramBotClient(
        token,
        CircuitBreakerRegistry.ofDefaults(),
        BulkheadRegistry.ofDefaults(),
        RetryRegistry.ofDefaults(),
        RateLimiterRegistry.ofDefaults(),
    )

    @Test
    fun `isConfigured returns false for blank token`() {
        assertFalse(client("").isConfigured)
    }

    @Test
    fun `isConfigured returns true for non-blank token`() {
        assertTrue(client("test-bot-token").isConfigured)
    }

    @Test
    fun `sendMessage does nothing when not configured`() {
        // Should not throw — returns early before creating RestClient
        assertDoesNotThrow {
            client("").sendMessage(123L, "test message")
        }
    }

    @Test
    fun `sendMessageWithWebAppButton does nothing when not configured`() {
        assertDoesNotThrow {
            client("").sendMessageWithWebAppButton(123L, "text", "button", "https://example.com")
        }
    }

    @Test
    fun `setChatMenuButton does nothing when not configured`() {
        assertDoesNotThrow {
            client("").setChatMenuButton(123L, "https://qleex.com", "Открыть Qleex")
        }
    }

    @Test
    fun `setChatMenuButton does nothing when webAppUrl is blank`() {
        assertDoesNotThrow {
            client("test-bot-token").setChatMenuButton(123L, "  ", "Открыть Qleex")
        }
    }

    @Test
    fun `setChatMenuButton does nothing when text is blank`() {
        assertDoesNotThrow {
            client("test-bot-token").setChatMenuButton(123L, "https://qleex.com", "  ")
        }
    }

    @Test
    fun `MAX_MESSAGE_LENGTH is 4096`() {
        assertEquals(4096, TelegramBotClient.MAX_MESSAGE_LENGTH)
    }
}
