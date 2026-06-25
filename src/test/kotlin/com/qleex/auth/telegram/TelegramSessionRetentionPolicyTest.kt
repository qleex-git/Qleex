package com.qleex.auth.telegram

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Pin for [TelegramSessionRetentionPolicy].
 *
 * `telegram_login_sessions` are short-lived (5 min TTL); expired rows are held
 * for an extra 7-day forensics buffer (mass-bot-abuse investigation). Default 7
 * days, override via `app.auth.retention.telegram-session-days`. The policy
 * computes a cutoff `retentionDays` before `now` and delegates to
 * [TelegramSessionCleanupService.deleteCreatedBefore].
 */
@ExtendWith(MockitoExtension::class)
class TelegramSessionRetentionPolicyTest {

    @Mock lateinit var cleanupService: TelegramSessionCleanupService

    private val frozenNow = Instant.parse("2026-05-21T12:00:00Z")

    @Test
    fun `cleanup uses cutoff = now minus configured retention days`() {
        val policy = TelegramSessionRetentionPolicy(cleanupService, retentionDays = 7)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(cleanupService).deleteCreatedBefore(capture())
            assertEquals(7L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `cleanup passes the exact cutoff instant (now minus 7 days) to the cleanup service`() {
        val policy = TelegramSessionRetentionPolicy(cleanupService, retentionDays = 7)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        verify(cleanupService).deleteCreatedBefore(eq(frozenNow.minus(7, ChronoUnit.DAYS)))
    }

    @Test
    fun `cleanup returns the row count from the cleanup service (no inflation, no swallowing)`() {
        val policy = TelegramSessionRetentionPolicy(cleanupService, retentionDays = 7)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(8)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(8, deleted)
    }

    @Test
    fun `cleanup returns zero when nothing to delete`() {
        val policy = TelegramSessionRetentionPolicy(cleanupService, retentionDays = 7)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(0)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(0, deleted)
    }

    @Test
    fun `policy name is stable identifier 'telegram_login_sessions'`() {
        // RetentionScheduler tags `cleanup.deleted_count{policy="telegram_login_sessions"}`.
        val policy = TelegramSessionRetentionPolicy(cleanupService, retentionDays = 7)
        assertEquals("telegram_login_sessions", policy.name)
    }

    @Test
    fun `custom retention days override respected`() {
        val policy = TelegramSessionRetentionPolicy(cleanupService, retentionDays = 14)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(cleanupService).deleteCreatedBefore(capture())
            assertEquals(14L, Duration.between(firstValue, frozenNow).toDays())
        }
    }
}
