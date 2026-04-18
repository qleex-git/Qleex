package com.qleex.auth

import org.slf4j.LoggerFactory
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
    private val log = LoggerFactory.getLogger(javaClass)
    private val prefix = "refresh:used:"
    private val ttl: Duration = Duration.ofMillis(refreshTokenExpiration)

    fun markAsUsed(tokenHash: String, userId: UUID) {
        try {
            redisTemplate.opsForValue().set("$prefix$tokenHash", userId.toString(), ttl)
        } catch (e: Exception) {
            log.error("SECURITY: failed to mark refresh token as used: {}", e.message)
            throw e  // fail-closed: force re-auth rather than allow replay
        }
    }

    fun checkReuse(tokenHash: String): UUID? =
        try {
            redisTemplate.opsForValue().get("$prefix$tokenHash")?.let { UUID.fromString(it) }
        } catch (e: Exception) {
            log.error("SECURITY: refresh token reuse check failed (Redis unavailable), denying refresh: {}", e.message)
            throw org.springframework.security.authentication.BadCredentialsException("Service temporarily unavailable")
        }
}
