package com.qleex.auth.otp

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
 * Pin for [OtpCodeRetentionPolicy].
 *
 * `otp_codes` carry the phone/email identifier (PII). The rate-limit window is
 * 10 min; rows are kept for the operator's forensic-audit need (mass-OTP-abuse
 * investigation) but no longer. Default 7 days, override via
 * `app.auth.retention.otp-days`. The policy computes a cutoff `retentionDays`
 * before `now` and delegates to
 * [OtpCodeCleanupService.deleteCreatedBefore] (a thin transactional wrapper
 * over the repository, present to honour the "schedulers must not depend on
 * repositories" architecture rule).
 */
@ExtendWith(MockitoExtension::class)
class OtpCodeRetentionPolicyTest {

    @Mock lateinit var cleanupService: OtpCodeCleanupService

    private val frozenNow = Instant.parse("2026-05-21T12:00:00Z")

    @Test
    fun `cleanup uses cutoff = now minus configured retention days`() {
        val policy = OtpCodeRetentionPolicy(cleanupService, retentionDays = 7)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(cleanupService).deleteCreatedBefore(capture())
            assertEquals(7L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `cleanup passes the exact cutoff instant (now minus 7 days) to the cleanup service`() {
        val policy = OtpCodeRetentionPolicy(cleanupService, retentionDays = 7)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        verify(cleanupService).deleteCreatedBefore(eq(frozenNow.minus(7, ChronoUnit.DAYS)))
    }

    @Test
    fun `cleanup returns the row count from the cleanup service (no inflation, no swallowing)`() {
        val policy = OtpCodeRetentionPolicy(cleanupService, retentionDays = 7)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(9)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(9, deleted)
    }

    @Test
    fun `cleanup returns zero when nothing to delete`() {
        val policy = OtpCodeRetentionPolicy(cleanupService, retentionDays = 7)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(0)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(0, deleted)
    }

    @Test
    fun `policy name is stable identifier 'otp_codes'`() {
        // RetentionScheduler tags `cleanup.deleted_count{policy="otp_codes"}`.
        val policy = OtpCodeRetentionPolicy(cleanupService, retentionDays = 7)
        assertEquals("otp_codes", policy.name)
    }

    @Test
    fun `custom retention days override respected`() {
        val policy = OtpCodeRetentionPolicy(cleanupService, retentionDays = 3)
        whenever(cleanupService.deleteCreatedBefore(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(cleanupService).deleteCreatedBefore(capture())
            assertEquals(3L, Duration.between(firstValue, frozenNow).toDays())
        }
    }
}
