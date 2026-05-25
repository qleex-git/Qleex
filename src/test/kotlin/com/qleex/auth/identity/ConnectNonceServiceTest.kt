package com.qleex.auth.identity

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.data.redis.RedisConnectionFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import java.util.UUID

/**
 * Behavioural tests for [ConnectNonceService]. Closes the replay-defence
 * surface for the Stage 4 OAuth connect path — the nonce is the single-use
 * binding between a /connect-nonce call and the subsequent /connect/google
 * call.
 *
 * Critical invariants pinned:
 *  - issue returns a non-blank random string (don't ship empty nonce)
 *  - issue stores the key with the configured TTL (no perpetual nonces)
 *  - consume returns true exactly once (single-use via GETDEL)
 *  - consume returns false on Redis exception (fail-CLOSED — reject the
 *    connect rather than allow it without replay defence)
 *  - consume returns false on blank input (no oracle for "is nonce-empty an
 *    error vs valid-empty-stored-value?" ambiguity)
 *  - per-user key scoping (User A's nonce can't be consumed by User B)
 */
class ConnectNonceServiceTest {

    private val redisTemplate: StringRedisTemplate = mock()
    private val valueOps: ValueOperations<String, String> = mock()
    private val props = IdentityManagementProperties(
        enabled = true,
        connectNonceTtlSeconds = 300,
    )

    private lateinit var service: ConnectNonceService

    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val otherUserId = UUID.fromString("00000000-0000-0000-0000-0000000000bb")

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        service = ConnectNonceService(redisTemplate, props, environment = "test")
    }

    @Test
    fun `issue returns non-blank random string`() {
        val nonce = service.issue(userId)
        assertTrue(nonce.isNotBlank())
        // 32 bytes base64url-no-padding = 43 chars
        assertTrue(nonce.length >= 32, "Expected ≥32-char nonce, got ${nonce.length}")
    }

    @Test
    fun `issue stores with configured TTL`() {
        service.issue(userId)
        org.mockito.kotlin.verify(valueOps).set(any(), eq("1"), eq(Duration.ofSeconds(300)))
    }

    @Test
    fun `issue scopes key by userId`() {
        service.issue(userId)
        val keyCaptor = org.mockito.kotlin.argumentCaptor<String>()
        org.mockito.kotlin.verify(valueOps).set(keyCaptor.capture(), any<String>(), any<Duration>())
        assertTrue(keyCaptor.firstValue.contains(userId.toString()))
        assertTrue(keyCaptor.firstValue.startsWith("test:identity:connect_nonce:"))
    }

    @Test
    fun `consume returns true when key present (atomic GETDEL)`() {
        val nonce = "fake-nonce"
        whenever(valueOps.getAndDelete(any())).thenReturn("1")
        assertTrue(service.consume(userId, nonce))
    }

    @Test
    fun `consume returns false when key absent (already consumed or never issued)`() {
        whenever(valueOps.getAndDelete(any())).thenReturn(null)
        assertFalse(service.consume(userId, "any-nonce"))
    }

    @Test
    fun `consume returns false on blank nonce`() {
        assertFalse(service.consume(userId, ""))
        // No Redis call when input is invalid up-front.
        org.mockito.kotlin.verify(valueOps, org.mockito.kotlin.never()).getAndDelete(any())
    }

    @Test
    fun `consume fails CLOSED on Redis exception`() {
        whenever(valueOps.getAndDelete(any())).thenThrow(RedisConnectionFailureException("Redis down"))
        // Per the service KDoc: "Better to reject the connect than to allow
        // it without replay defence." Test pins this invariant.
        assertFalse(service.consume(userId, "any-nonce"))
    }

    @Test
    fun `consume per-user key scope — User A nonce not consumable by User B`() {
        // Issue against userId, capture the key Redis sees.
        service.issue(userId)
        val issuedKey = org.mockito.kotlin.argumentCaptor<String>().run {
            org.mockito.kotlin.verify(valueOps).set(capture(), any<String>(), any<Duration>())
            firstValue
        }
        // Now another user attempts to consume — different userId means a
        // different Redis key, so getAndDelete returns null even if the
        // same random nonce part was somehow guessed.
        whenever(valueOps.getAndDelete(any())).thenReturn(null)
        val attemptedKey = "test:identity:connect_nonce:$otherUserId:${issuedKey.substringAfterLast(":")}"
        assertFalse(service.consume(otherUserId, issuedKey.substringAfterLast(":")))
        // The mock captured the key the service queried — assert it carries
        // otherUserId (not userId).
        val consumedKey = org.mockito.kotlin.argumentCaptor<String>().run {
            org.mockito.kotlin.verify(valueOps).getAndDelete(capture())
            firstValue
        }
        assertTrue(consumedKey.contains(otherUserId.toString()))
        assertFalse(consumedKey.contains(userId.toString()))
        assertTrue(attemptedKey == consumedKey)
    }
}
