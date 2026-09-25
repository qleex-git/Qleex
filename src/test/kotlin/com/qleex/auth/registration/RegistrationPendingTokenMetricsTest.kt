package com.qleex.auth.registration

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class RegistrationPendingTokenMetricsTest {

    private val repository: RegistrationPendingTokenRepository = mock()
    private val registry = SimpleMeterRegistry()
    private val metrics = RegistrationPendingTokenMetrics(
        repository,
        registry,
        Clock.fixed(Instant.parse("2026-09-25T10:00:00Z"), ZoneOffset.UTC),
    ).also { it.register() }

    private fun gauge() = registry.get("registration.pending.tokens.live").gauge().value()

    @Test
    fun `a scrape never hits the database`() {
        repeat(3) { gauge() }
        verify(repository, never()).countLiveActive(any())
    }

    @Test
    fun `refresh publishes the count and a DB blip keeps the last known value`() {
        whenever(repository.countLiveActive(any())).thenReturn(42L)
        metrics.refresh()
        assertEquals(42.0, gauge())

        whenever(repository.countLiveActive(any())).thenThrow(RuntimeException("pool exhausted"))
        metrics.refresh()
        assertEquals(42.0, gauge(), "must not flat-line to 0 and hide a token flood")
    }
}
