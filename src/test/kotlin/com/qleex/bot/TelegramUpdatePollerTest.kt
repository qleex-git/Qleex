package com.qleex.bot

import com.qleex.bot.dto.TelegramUpdate
import com.qleex.bot.dto.TelegramUpdatesResponse
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import io.github.resilience4j.ratelimiter.RateLimiterRegistry
import io.github.resilience4j.retry.RetryRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TelegramUpdatePollerTest {

    @BeforeEach
    fun setUp() {
        TelegramUpdatePoller.resetForTest()
    }

    @Test
    fun `skips polling when bot is not configured`() {
        val botClient: TelegramBotClient = mock()
        val handler: TelegramUpdateHandler = mock()
        whenever(botClient.isConfigured).thenReturn(false)

        TelegramUpdatePoller.startPolling("test-unconfigured", botClient, handler)

        verify(botClient, never()).getUpdates(any(), any())
        verifyNoInteractions(handler)
    }

    @Test
    fun `polling loop processes updates and advances offset`() {
        val botClient: TelegramBotClient = mock()
        val handler: TelegramUpdateHandler = mock()
        whenever(botClient.isConfigured).thenReturn(true)

        val update1 = TelegramUpdate(updateId = 100, message = null)
        val update2 = TelegramUpdate(updateId = 101, message = null)

        val handlerLatch = CountDownLatch(2)
        doAnswer { handlerLatch.countDown() }.whenever(handler).handle(any())

        var callCount = 0
        whenever(botClient.getUpdates(any(), any())).thenAnswer {
            callCount++
            when (callCount) {
                1 -> TelegramUpdatesResponse(ok = true, result = listOf(update1, update2))
                else -> {
                    Thread.currentThread().interrupt()
                    TelegramUpdatesResponse(ok = false)
                }
            }
        }

        TelegramUpdatePoller.startPolling("test-polling", botClient, handler)

        assertTrue(handlerLatch.await(5, TimeUnit.SECONDS), "Handler should be called for both updates")

        verify(handler).handle(update1)
        verify(handler).handle(update2)
    }

    @Test
    fun `duplicate startPolling with same threadName skips`() {
        val botClient: TelegramBotClient = mock()
        val handler: TelegramUpdateHandler = mock()
        whenever(botClient.isConfigured).thenReturn(true)

        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        whenever(botClient.getUpdates(any(), any())).thenAnswer {
            // Signal the first poll thread is running, then BLOCK so it stays registered
            // in activePollers while we attempt the duplicate start. The old version
            // self-interrupted immediately, so the thread could exit (which deregisters
            // the name, see activePollers.remove on poller exit) BEFORE the second
            // startPolling — racing the dedup check and intermittently failing CI.
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            Thread.currentThread().interrupt()
            TelegramUpdatesResponse(ok = false)
        }

        TelegramUpdatePoller.startPolling("test-duplicate", botClient, handler)
        assertTrue(started.await(5, TimeUnit.SECONDS), "first poll thread should start")

        // Second call should skip (name already registered by the still-running first thread)
        val botClient2: TelegramBotClient = mock()
        val handler2: TelegramUpdateHandler = mock()
        whenever(botClient2.isConfigured).thenReturn(true)

        TelegramUpdatePoller.startPolling("test-duplicate", botClient2, handler2)

        verify(botClient2, never()).getUpdates(any(), any())

        release.countDown() // let the first thread finish + deregister for clean teardown
    }

    @Test
    fun `unconfigured bot skips polling`() {
        val botClient = TelegramBotClient(
            "",
            CircuitBreakerRegistry.ofDefaults(),
            BulkheadRegistry.ofDefaults(),
            RetryRegistry.ofDefaults(),
            RateLimiterRegistry.ofDefaults(),
        )
        val handler: TelegramUpdateHandler = mock()

        assertFalse(botClient.isConfigured)
        TelegramUpdatePoller.startPolling("test-empty-token", botClient, handler)

        verifyNoInteractions(handler)
    }
}
