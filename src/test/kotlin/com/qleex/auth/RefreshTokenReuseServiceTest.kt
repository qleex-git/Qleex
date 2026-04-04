package com.qleex.auth

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class RefreshTokenReuseServiceTest {

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var valueOperations: ValueOperations<String, String>

    private lateinit var service: RefreshTokenReuseService

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOperations)
        service = RefreshTokenReuseService(redisTemplate, 2_592_000_000L)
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
}
