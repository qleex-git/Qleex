package com.qleex.common.lock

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

@ExtendWith(MockitoExtension::class)
class SchedulerLockServiceTest {

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var valueOps: ValueOperations<String, String>

    private lateinit var lockService: SchedulerLockService

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        lockService = SchedulerLockService(redisTemplate, failOpen = false)
    }

    @Test
    fun `lock acquired - runs block and returns result`() {
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)

        val result = lockService.withLock("test-lock", Duration.ofSeconds(10)) { "done" }

        assertEquals("done", result)
        verify(redisTemplate).delete("scheduler:lock:test-lock")
    }

    @Test
    fun `lock acquired - releases key even when block throws`() {
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)

        assertThrows(RuntimeException::class.java) {
            lockService.withLock("test-lock", Duration.ofSeconds(10)) {
                throw RuntimeException("block failure")
            }
        }

        verify(redisTemplate).delete("scheduler:lock:test-lock")
    }

    @Test
    fun `lock busy - returns null without running block`() {
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(false)

        var executed = false
        val result = lockService.withLock("test-lock", Duration.ofSeconds(10)) { executed = true }

        assertNull(result)
        assertFalse(executed)
        verify(redisTemplate, never()).delete(any<String>())
    }

    @Test
    fun `redis exception on acquire - fail-closed by default - skips block and returns null`() {
        whenever(redisTemplate.opsForValue()).thenThrow(RuntimeException("Redis down"))

        var executed = false
        val result = lockService.withLock("test-lock", Duration.ofSeconds(10)) { executed = true }

        assertNull(result)
        assertFalse(executed)
    }

    @Test
    fun `redis exception on acquire - fail-open mode - runs block anyway`() {
        whenever(redisTemplate.opsForValue()).thenThrow(RuntimeException("Redis down"))
        val failOpenService = SchedulerLockService(redisTemplate, failOpen = true)

        var executed = false
        failOpenService.withLock("test-lock", Duration.ofSeconds(10)) { executed = true }

        assertTrue(executed)
    }
}
