package com.qleex.bot

import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * F50 — persists each bot's last acknowledged Telegram `update_id` to Redis so
 * a JVM restart resumes from the boundary instead of replaying every update
 * Telegram has buffered for the past 24h.
 *
 * TTL = 7 days. This is intentionally longer than Telegram's own retention so
 * that a multi-day deployment outage still resumes correctly; older keys are
 * harmless because Telegram's buffer would already have aged them out.
 */
@Component
class RedisBotOffsetStore(
    private val redisTemplate: StringRedisTemplate,
) : TelegramUpdatePoller.OffsetStore {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        private val OFFSET_TTL: Duration = Duration.ofDays(7)
    }

    override fun load(threadName: String): Long {
        val raw = runCatching { redisTemplate.opsForValue().get(key(threadName)) }
            .onFailure { log.warn("Redis offset load failed for {}: {}", threadName, it.message) }
            .getOrNull()
        return raw?.toLongOrNull() ?: 0L
    }

    override fun save(threadName: String, offset: Long) {
        runCatching {
            redisTemplate.opsForValue().set(key(threadName), offset.toString(), OFFSET_TTL)
        }.onFailure {
            // Persistence is best-effort. A Redis hiccup loses the offset
            // checkpoint for the duration of the outage; the next poll round
            // will rediscover the position via Telegram's own offset
            // semantics (`offset = update_id + 1` after each handled batch).
            log.warn("Redis offset save failed for {}: {}", threadName, it.message)
        }
    }

    private fun key(threadName: String): String = "bot:offset:$threadName"
}
