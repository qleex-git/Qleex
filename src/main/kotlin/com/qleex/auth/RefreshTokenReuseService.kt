package com.qleex.auth

import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.UUID

@Service
class RefreshTokenReuseService(
    private val redisTemplate: StringRedisTemplate,
    @Value("\${app.jwt.refresh-token-expiration}") private val refreshTokenExpiration: Long,
) {
    private val prefix = "refresh:used:"
    private val ttl: Duration = Duration.ofMillis(refreshTokenExpiration)

    fun markAsUsed(tokenHash: String, userId: UUID) {
        redisTemplate.opsForValue().set("$prefix$tokenHash", userId.toString(), ttl)
    }

    fun checkReuse(tokenHash: String): UUID? = redisTemplate.opsForValue().get("$prefix$tokenHash")?.let { UUID.fromString(it) }
}
