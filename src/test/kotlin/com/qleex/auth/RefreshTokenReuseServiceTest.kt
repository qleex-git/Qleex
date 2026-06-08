package com.qleex.auth

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import java.util.UUID

@ExtendWith(MockitoExtension::class)
// Lenient: the leeway=0 kill-switch test never reaches the opsForValue() stub.
@MockitoSettings(strictness = Strictness.LENIENT)
class RefreshTokenReuseServiceTest {

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var valueOperations: ValueOperations<String, String>

    private lateinit var service: RefreshTokenReuseService

    private val leewaySeconds = 20L

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOperations)
        service = RefreshTokenReuseService(redisTemplate, 2_592_000_000L, leewaySeconds)
    }

    @Test
    fun `markAsUsed stores token hash with userId in Redis`() {
        val tokenHash = "abc123hash"
        val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")

        service.markAsUsed(tokenHash, userId)

        verify(valueOperations).set(
            eq("refresh:used:abc123hash"),
            eq(userId.toString()),
            eq(Duration.ofDays(30)),
        )
    }

    @Test
    fun `checkReuse returns userId when token was previously used`() {
        val tokenHash = "abc123hash"
        val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        whenever(valueOperations.get("refresh:used:abc123hash")).thenReturn(userId.toString())

        val result = service.checkReuse(tokenHash)

        assertEquals(userId, result)
    }

    @Test
    fun `checkReuse returns null when token was never used`() {
        whenever(valueOperations.get("refresh:used:unknown")).thenReturn(null)

        val result = service.checkReuse("unknown")

        assertNull(result)
    }

    // ── Reuse-leeway (grace) ────────────────────────────────────────────────

    @Test
    fun `markGrace stores hash to deviceId with leeway TTL`() {
        service.markGrace("h1", "device-A")

        verify(valueOperations).set(
            eq("refresh:grace:h1"),
            eq("device-A"),
            eq(Duration.ofSeconds(20)),
        )
    }

    @Test
    fun `markGrace stores a sentinel for legacy null-device tokens`() {
        service.markGrace("h2", null)

        verify(valueOperations).set(eq("refresh:grace:h2"), eq("_none_"), eq(Duration.ofSeconds(20)))
    }

    @Test
    fun `checkGrace is true only for the same device inside the window`() {
        whenever(valueOperations.get("refresh:grace:h3")).thenReturn("device-A")

        assertTrue(service.checkGrace("h3", "device-A"))
        assertFalse(service.checkGrace("h3", "device-B"))
    }

    @Test
    fun `checkGrace is false when no grace marker exists`() {
        whenever(valueOperations.get("refresh:grace:gone")).thenReturn(null)

        assertFalse(service.checkGrace("gone", "device-A"))
    }

    @Test
    fun `checkGrace is true for a legacy null-device token replayed without deviceId`() {
        whenever(valueOperations.get("refresh:grace:h-legacy")).thenReturn("_none_")

        assertTrue(service.checkGrace("h-legacy", null))
    }

    @Test
    fun `checkGrace is false when a legacy grace marker is presented from a different device`() {
        whenever(valueOperations.get("refresh:grace:h-legacy")).thenReturn("_none_")

        assertFalse(service.checkGrace("h-legacy", "attacker-device"))
    }

    @Test
    fun `checkGrace read error is a cache-miss (false), never escalates to reuse`() {
        whenever(valueOperations.get(any())).thenThrow(RuntimeException("redis down"))

        // Must NOT throw — a transient Redis blip cannot trigger revocation.
        assertFalse(service.checkGrace("h4", "device-A"))
    }

    @Test
    fun `markGrace write failure does not throw (rotation must proceed)`() {
        whenever(valueOperations.set(any(), any(), any<Duration>()))
            .thenThrow(RuntimeException("redis down"))

        // Best-effort: swallow so rotation isn't blocked by a grace-write blip.
        service.markGrace("h5", "device-A")
    }

    @Test
    fun `leeway=0 kill-switch makes markGrace and checkGrace no-ops`() {
        val killSwitched = RefreshTokenReuseService(redisTemplate, 2_592_000_000L, 0L)

        killSwitched.markGrace("h6", "device-A")
        assertFalse(killSwitched.checkGrace("h6", "device-A"))
        assertFalse(killSwitched.leewayEnabled)

        // No Redis interaction at all on the grace path when disabled.
        verify(valueOperations, never()).set(eq("refresh:grace:h6"), any(), any<Duration>())
        verify(valueOperations, never()).get("refresh:grace:h6")
    }
}
