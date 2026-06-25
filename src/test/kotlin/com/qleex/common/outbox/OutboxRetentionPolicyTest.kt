package com.qleex.common.outbox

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
 * F82 — pin for [OutboxRetentionPolicy].
 *
 * 152-ФЗ compliance: processed outbox payloads carry PII (client names,
 * master details, booking timestamps) and must be hard-deleted once the
 * operational rationale lapses. The policy computes a cutoff `retentionDays`
 * before `now` and passes it unchanged to
 * [OutboxRepository.deleteProcessedOlderThan]. A drift in the default window
 * or a dropped cleanup hook is caught here.
 *
 * Mirrors EmailEngagementRetentionPolicyTest exactly.
 */
@ExtendWith(MockitoExtension::class)
class OutboxRetentionPolicyTest {

    @Mock lateinit var repository: OutboxRepository

    private val frozenNow = Instant.parse("2026-05-21T12:00:00Z")

    @Test
    fun `cleanup uses cutoff = now minus configured retention days`() {
        val policy = OutboxRetentionPolicy(repository, retentionDays = 30)
        whenever(repository.deleteProcessedOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteProcessedOlderThan(capture())
            assertEquals(30L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `cleanup passes the exact cutoff instant (now minus 30 days) to the repository`() {
        val policy = OutboxRetentionPolicy(repository, retentionDays = 30)
        whenever(repository.deleteProcessedOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        verify(repository).deleteProcessedOlderThan(eq(frozenNow.minus(30, ChronoUnit.DAYS)))
    }

    @Test
    fun `cleanup returns the row count from the repository (no inflation, no swallowing)`() {
        val policy = OutboxRetentionPolicy(repository, retentionDays = 30)
        whenever(repository.deleteProcessedOlderThan(any())).thenReturn(42)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(42, deleted)
    }

    @Test
    fun `cleanup returns zero when repository reports nothing to delete`() {
        val policy = OutboxRetentionPolicy(repository, retentionDays = 30)
        whenever(repository.deleteProcessedOlderThan(any())).thenReturn(0)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(0, deleted)
    }

    @Test
    fun `policy name is stable identifier 'outbox_events_processed'`() {
        // The RetentionScheduler uses the name as a Micrometer tag and log
        // marker. Renaming this string breaks Grafana dashboards keyed on
        // `cleanup.deleted_count{policy="outbox_events_processed"}`.
        val policy = OutboxRetentionPolicy(repository, retentionDays = 30)
        assertEquals("outbox_events_processed", policy.name)
    }

    @Test
    fun `custom retention days override respected (152-ФЗ ops dial)`() {
        // Ops may shorten the window via `app.outbox.retention.processed-days`
        // without a code change. Pin the override pathway works.
        val policy = OutboxRetentionPolicy(repository, retentionDays = 7)
        whenever(repository.deleteProcessedOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteProcessedOlderThan(capture())
            assertEquals(7L, Duration.between(firstValue, frozenNow).toDays())
        }
    }
}
