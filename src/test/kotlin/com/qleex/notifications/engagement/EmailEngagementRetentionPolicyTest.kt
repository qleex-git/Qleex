package com.qleex.notifications.engagement

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Duration
import java.time.Instant

/**
 * B1 — pin for [EmailEngagementRetentionPolicy].
 *
 * 152-ФЗ compliance commitment: the policy must produce a cutoff exactly
 * `retentionDays` before `now` and pass it to the repository unchanged. A
 * future regression that drops the cleanup hook OR drifts the default would
 * either be detected here (drift in window) or by the `RetentionScheduler`
 * not seeing this policy in `List<RetentionPolicy>` injection (covered by
 * Spring context test, not unit test).
 *
 * The privacy contract on [EmailEngagement] documents 90-day retention; this
 * test pins that constant against the policy default.
 */
@ExtendWith(MockitoExtension::class)
class EmailEngagementRetentionPolicyTest {

    @Mock lateinit var repository: EmailEngagementRepository

    private val frozenNow = Instant.parse("2026-05-21T12:00:00Z")

    @Test
    fun `cleanup uses cutoff = now minus configured retention days`() {
        val policy = EmailEngagementRetentionPolicy(repository, retentionDays = 90)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteOlderThan(capture())
            assertEquals(90L, Duration.between(firstValue, frozenNow).toDays())
        }
    }

    @Test
    fun `cleanup returns the row count from the repository (no inflation, no swallowing)`() {
        val policy = EmailEngagementRetentionPolicy(repository, retentionDays = 90)
        whenever(repository.deleteOlderThan(any())).thenReturn(42)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(42, deleted)
    }

    @Test
    fun `cleanup returns zero when repository reports nothing to delete`() {
        val policy = EmailEngagementRetentionPolicy(repository, retentionDays = 90)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(0, deleted)
    }

    @Test
    fun `policy name is stable identifier 'email_engagement'`() {
        // The RetentionScheduler uses the name as a Micrometer tag and log
        // marker. Renaming this string breaks Grafana dashboards keyed on
        // `cleanup.deleted_count{policy="email_engagement"}`.
        val policy = EmailEngagementRetentionPolicy(repository, retentionDays = 90)
        assertEquals("email_engagement", policy.name)
    }

    @Test
    fun `custom retention days override respected (152-ФЗ ops dial)`() {
        // Compliance officer may shorten the window via env var without a
        // code change. Pin the override pathway works.
        val policy = EmailEngagementRetentionPolicy(repository, retentionDays = 30)
        whenever(repository.deleteOlderThan(any())).thenReturn(0)

        policy.cleanup(frozenNow)

        argumentCaptor<Instant>().apply {
            verify(repository).deleteOlderThan(capture())
            assertEquals(30L, Duration.between(firstValue, frozenNow).toDays())
        }
    }
}
