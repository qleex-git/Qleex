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
import org.springframework.data.redis.core.script.RedisScript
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
    fun `lock acquired - runs block and returns result via CAD release`() {
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(redisTemplate.execute(any<RedisScript<Long>>(), any<List<String>>(), any())).thenReturn(1L)

        val result = lockService.withLock("test-lock", Duration.ofSeconds(10)) { "done" }

        assertEquals("done", result)
        // F6: release goes through Lua compare-and-delete script, not raw delete().
        verify(redisTemplate).execute(any<RedisScript<Long>>(), eq(listOf("scheduler:lock:test-lock")), any())
    }

    @Test
    fun `lock acquired - releases key even when block throws`() {
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(redisTemplate.execute(any<RedisScript<Long>>(), any<List<String>>(), any())).thenReturn(1L)

        assertThrows(RuntimeException::class.java) {
            lockService.withLock("test-lock", Duration.ofSeconds(10)) {
                throw RuntimeException("block failure")
            }
        }

        verify(redisTemplate).execute(any<RedisScript<Long>>(), eq(listOf("scheduler:lock:test-lock")), any())
    }

    @Test
    fun `lock busy - returns null without running block`() {
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(false)

        var executed = false
        val result = lockService.withLock("test-lock", Duration.ofSeconds(10)) { executed = true }

        assertNull(result)
        assertFalse(executed)
        verify(redisTemplate, never()).execute(any<RedisScript<Long>>(), any<List<String>>(), any())
    }

    @Test
    fun `lock release with mismatched token does not affect other instance lock`() {
        // F6: simulate the overrun case — TTL expired, another instance acquired
        // with its own token. Our finally-release Lua returns 0 (no DEL). We
        // log a warning but never delete the wrong instance's lock.
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(redisTemplate.execute(any<RedisScript<Long>>(), any<List<String>>(), any())).thenReturn(0L)

        val result = lockService.withLock("test-lock", Duration.ofSeconds(10)) { "done" }

        assertEquals("done", result)
        verify(redisTemplate).execute(any<RedisScript<Long>>(), eq(listOf("scheduler:lock:test-lock")), any())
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
