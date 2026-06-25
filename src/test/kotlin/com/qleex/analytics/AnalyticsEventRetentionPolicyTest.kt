package com.qleex.analytics

import com.qleex.analytics.repository.AnalyticsEventRepository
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
 * F79 — pin for [AnalyticsEventRetentionPolicy].
 *
 * `analytics_events` carry `ip_address`, `user_agent`, resolved `userId`, page
 * URLs and referrers — personal data under 152-ФЗ / Roskomnadzor guidance. The
 * policy computes a cutoff `retentionDays` before `now` and passes it to
 * [AnalyticsEventRepository.deleteOlderThan]. Mirrors
 * EmailEngagementRetentionPolicyTest exactly.
 */
@ExtendWith(MockitoExtension::class)
class AnalyticsEventRetentionPolicyTest {

    @Mock lateinit var repository: AnalyticsEventRepository

    private val frozenNow = Instant.parse("2026-05-21T12:00:00Z")

    @Test
    fun `cleanup uses cutoff = now minus configured retention days`() {
        val policy = AnalyticsEventRetentionPolicy(repository, retentionDays = 90)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteOlderThan(capture())
            assertEquals(90L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `cleanup passes the exact cutoff instant (now minus 90 days) to the repository`() {
        val policy = AnalyticsEventRetentionPolicy(repository, retentionDays = 90)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        verify(repository).deleteOlderThan(eq(frozenNow.minus(90, ChronoUnit.DAYS)))
    }

    @Test
    fun `cleanup returns the row count from the repository (no inflation, no swallowing)`() {
        val policy = AnalyticsEventRetentionPolicy(repository, retentionDays = 90)
        whenever(repository.deleteOlderThan(any())).thenReturn(123)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(123, deleted)
    }

    @Test
    fun `cleanup returns zero when repository reports nothing to delete`() {
        val policy = AnalyticsEventRetentionPolicy(repository, retentionDays = 90)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(0, deleted)
    }

    @Test
    fun `policy name is stable identifier 'analytics_events'`() {
        // RetentionScheduler tags `cleanup.deleted_count{policy="analytics_events"}`.
        val policy = AnalyticsEventRetentionPolicy(repository, retentionDays = 90)
        assertEquals("analytics_events", policy.name)
    }

    @Test
    fun `custom retention days override respected (152-ФЗ ops dial)`() {
        // Compliance officer may shorten the window via
        // `app.analytics.retention.events-days` without a code change.
        val policy = AnalyticsEventRetentionPolicy(repository, retentionDays = 30)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteOlderThan(capture())
            assertEquals(30L, Duration.between(firstValue, frozenNow).toDays())
        }
    }
}
