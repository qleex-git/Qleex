package com.qleex.common.redis

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName
import java.time.Duration

/**
 * Lua-скрипт [incrementInWindow] против настоящего Redis: мок не проверит, что
 * INCR и PEXPIRE действительно идут одной операцией и что ключ без TTL лечится.
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RedisWindowCounterIntegrationTest {

    private val redis = GenericContainer(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379)
    private lateinit var factory: LettuceConnectionFactory
    private lateinit var template: StringRedisTemplate

    @BeforeAll
    fun start() {
        redis.start()
        factory = LettuceConnectionFactory(redis.host, redis.getMappedPort(6379)).apply { afterPropertiesSet() }
        template = StringRedisTemplate(factory)
    }

    @AfterAll
    fun stop() {
        factory.destroy()
        redis.stop()
    }

    @Test
    fun `counts up and arms the window TTL on the first hit`() {
        assertEquals(1L, template.incrementInWindow("k:first", Duration.ofMinutes(1)))
        assertEquals(2L, template.incrementInWindow("k:first", Duration.ofMinutes(1)))
        val ttl = template.getExpire("k:first")
        assertTrue(ttl in 1..60, "TTL must be armed, was $ttl")
    }

    @Test
    fun `heals a key that lost its TTL instead of limiting forever`() {
        // Состояние, которое оставлял старый код при обрыве между INCR и EXPIRE.
        template.opsForValue().set("k:leaked", "7")
        assertEquals(-1L, template.getExpire("k:leaked"))

        assertEquals(8L, template.incrementInWindow("k:leaked", Duration.ofMinutes(1)))
        assertTrue(template.getExpire("k:leaked") > 0, "leaked key must get a TTL back")
    }

    @Test
    fun `does not extend an already-armed window`() {
        template.incrementInWindow("k:window", Duration.ofSeconds(30))
        template.incrementInWindow("k:window", Duration.ofHours(1))
        assertTrue(template.getExpire("k:window") <= 30, "fixed window must not slide")
    }
}
