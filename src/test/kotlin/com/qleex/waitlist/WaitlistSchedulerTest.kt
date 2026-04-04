package com.qleex.waitlist

import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.waitlist.repository.WaitlistEntryRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.*

@ExtendWith(MockitoExtension::class)
class WaitlistSchedulerTest {

    @Mock lateinit var repository: WaitlistEntryRepository

    @Mock lateinit var waitlistService: WaitlistService

    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.parse("2026-03-22T10:00:00Z"), ZoneId.of("UTC"))

    private lateinit var scheduler: WaitlistScheduler

    @BeforeEach
    fun setUp() {
        scheduler = WaitlistScheduler(repository, waitlistService, executor, meterRegistry, clock)
    }

    @Test
    fun `expireActiveEntries calls repository`() {
        val now = Instant.now(clock)
        whenever(repository.expireActiveEntries(now)).thenReturn(5)

        val result = scheduler.expireActiveEntries(now)

        assertEquals(5, result)
        verify(repository).expireActiveEntries(now)
    }

    @Test
    fun `expireOfferedEntries calls repository`() {
        val now = Instant.now(clock)
        whenever(repository.expireOfferedEntries(now)).thenReturn(3)

        val result = scheduler.expireOfferedEntries(now)

        assertEquals(3, result)
        verify(repository).expireOfferedEntries(now)
    }
}
