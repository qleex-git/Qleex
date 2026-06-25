package com.qleex.consent

import com.qleex.consent.repository.ConsentAuditLogRepository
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
 * F80 — pin for [ConsentAuditRetentionPolicy].
 *
 * `consent_audit_entries` carry `ip_address` and `user_agent` for forensic
 * proof of the consent decision. 152-ФЗ proportionality bounds how long that
 * proof is kept; the default window is 5 years (1825 days — long end of GDPR
 * analog windows), override via `app.consent.retention.audit-days`. The policy
 * computes a cutoff `retentionDays` before `now` and passes it to
 * [ConsentAuditLogRepository.deleteOlderThan].
 */
@ExtendWith(MockitoExtension::class)
class ConsentAuditRetentionPolicyTest {

    @Mock lateinit var repository: ConsentAuditLogRepository

    private val frozenNow = Instant.parse("2026-05-21T12:00:00Z")

    @Test
    fun `cleanup uses cutoff = now minus configured retention days (5-year default)`() {
        val policy = ConsentAuditRetentionPolicy(repository, retentionDays = 1825)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteOlderThan(capture())
            assertEquals(1825L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `cleanup passes the exact cutoff instant (now minus 1825 days) to the repository`() {
        val policy = ConsentAuditRetentionPolicy(repository, retentionDays = 1825)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        verify(repository).deleteOlderThan(eq(frozenNow.minus(1825, ChronoUnit.DAYS)))
    }

    @Test
    fun `cleanup returns the row count from the repository (no inflation, no swallowing)`() {
        val policy = ConsentAuditRetentionPolicy(repository, retentionDays = 1825)
        whenever(repository.deleteOlderThan(any())).thenReturn(4)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(4, deleted)
    }

    @Test
    fun `cleanup returns zero when repository reports nothing to delete`() {
        val policy = ConsentAuditRetentionPolicy(repository, retentionDays = 1825)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(0, deleted)
    }

    @Test
    fun `policy name is stable identifier 'consent_audit_entries'`() {
        // RetentionScheduler tags `cleanup.deleted_count{policy="consent_audit_entries"}`.
        val policy = ConsentAuditRetentionPolicy(repository, retentionDays = 1825)
        assertEquals("consent_audit_entries", policy.name)
    }

    @Test
    fun `custom retention days override respected (152-ФЗ proportionality dial)`() {
        // Compliance may shorten the window via `app.consent.retention.audit-days`.
        val policy = ConsentAuditRetentionPolicy(repository, retentionDays = 365)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteOlderThan(capture())
            assertEquals(365L, Duration.between(firstValue, frozenNow).toDays())
        }
    }
}
