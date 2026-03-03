package com.qleex.common.lock

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration

@Component
class SchedulerLockService(
    private val redisTemplate: StringRedisTemplate,
    @Value("\${app.scheduler.lock.fail-open:false}") private val failOpen: Boolean = false,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun <T> withLock(name: String, lockAtMostFor: Duration, block: () -> T): T? {
        val key = "scheduler:lock:$name"
        val acquired: Boolean
        try {
            acquired = redisTemplate.opsForValue().setIfAbsent(key, "locked", lockAtMostFor) ?: false
        } catch (e: Exception) {
            return if (failOpen) {
                log.warn("Redis lock unavailable for {}, running without lock (fail-open): {}", name, e.message)
                block()
            } else {
                log.error("Redis lock unavailable for {}, skipping run (fail-closed): {}", name, e.message)
                null
            }
        }
        if (!acquired) {
            log.debug("Lock {} busy, skipping run", name)
            return null
        }
        return try {
            block()
        } finally {
            runCatching { redisTemplate.delete(key) }
        }
    }
}
