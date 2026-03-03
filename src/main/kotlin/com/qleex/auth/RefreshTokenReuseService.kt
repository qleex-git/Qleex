package com.qleex.auth

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.UUID

@Service
class RefreshTokenReuseService(
    private val redisTemplate: StringRedisTemplate,
) {
    private val prefix = "refresh:used:"
    private val ttl = Duration.ofDays(30)

    fun markAsUsed(tokenHash: String, userId: UUID) {
        redisTemplate.opsForValue().set("$prefix$tokenHash", userId.toString(), ttl)
    }

    fun checkReuse(tokenHash: String): UUID? {
        return redisTemplate.opsForValue().get("$prefix$tokenHash")?.let { UUID.fromString(it) }
    }
}
