package com.qleex.users

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import java.time.Instant

/**
 * Pin for [RefreshTokenRetentionPolicy].
 *
 * Unlike the cutoff-arithmetic policies, refresh-token cleanup is anchored on
 * the token's own `expires_at` column, NOT a wall-clock cutoff. The policy
 * therefore deliberately IGNORES the [now] argument and delegates entirely to
 * [RefreshTokenCleanupService.deleteExpired] — which derives `Instant.now()`
 * from its own injected [java.time.Clock]. This indirection closes a
 * privilege-abuse vector (a caller passing `Instant.MAX` would otherwise wipe
 * all refresh tokens). These tests pin that the policy never leaks `now` into
 * the cleanup call.
 */
@ExtendWith(MockitoExtension::class)
class RefreshTokenRetentionPolicyTest {

    @Mock lateinit var cleanupService: RefreshTokenCleanupService

    private val frozenNow = Instant.parse("2026-05-21T12:00:00Z")

    @Test
    fun `cleanup delegates to deleteExpired and returns its row count`() {
        val policy = RefreshTokenRetentionPolicy(cleanupService)
        whenever(cleanupService.deleteExpired()).thenReturn(11)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(11, deleted)
        verify(cleanupService).deleteExpired()
    }

    @Test
    fun `cleanup returns zero when nothing has expired`() {
        val policy = RefreshTokenRetentionPolicy(cleanupService)
        whenever(cleanupService.deleteExpired()).thenReturn(0)

        val deleted = policy.cleanup(frozenNow)

        assertEquals(0, deleted)
    }

    @Test
    fun `cleanup IGNORES the now argument entirely (expires_at-anchored, no privilege-abuse vector)`() {
        // The security contract: passing a far-future or far-past instant must
        // not change behaviour. deleteExpired() takes no Instant argument; the
        // policy must never forward `now`. We verify by calling with a
        // deliberately dangerous Instant.MAX and asserting the same single,
        // argument-less delegation.
        val policy = RefreshTokenRetentionPolicy(cleanupService)
        whenever(cleanupService.deleteExpired()).thenReturn(0)

        policy.cleanup(Instant.MAX)

        verify(cleanupService).deleteExpired()
        verifyNoMoreInteractions(cleanupService)
    }

    @Test
    fun `policy name is stable identifier 'refresh_tokens'`() {
        // RetentionScheduler tags `cleanup.deleted_count{policy="refresh_tokens"}`.
        val policy = RefreshTokenRetentionPolicy(cleanupService)
        assertEquals("refresh_tokens", policy.name)
    }

    @Test
    fun `cleanup invokes the service exactly once per run`() {
        val policy = RefreshTokenRetentionPolicy(cleanupService)
        whenever(cleanupService.deleteExpired()).thenReturn(3)

        policy.cleanup(frozenNow)

        verify(cleanupService, times(1)).deleteExpired()
    }
}
