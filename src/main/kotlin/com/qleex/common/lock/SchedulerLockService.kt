package com.qleex.common.lock

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID

/**
 * Distributed scheduler lock backed by Redis.
 *
 * F6 — Each `withLock` invocation generates a UUID **token** and writes it as
 * the lock value (instead of a constant `"locked"`). Release uses a Lua
 * compare-and-delete (CAD) script that only deletes the key when the stored
 * value matches the caller's token. Without this guard, a process whose
 * critical section overran the TTL could delete a different instance's lock
 * on `finally` — a classic Redlock pitfall — and two instances would then
 * run concurrently.
 *
 * The CAD pattern is the same one Redlock prescribes for single-Redis
 * deployments: cheap, atomic, and resistant to clock skew between the
 * Redis-side TTL and the JVM-side stopwatch.
 */
@Component
class SchedulerLockService(
    private val redisTemplate: StringRedisTemplate,
    @Value("\${app.scheduler.lock.fail-open:false}") private val failOpen: Boolean = false,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val releaseScript: DefaultRedisScript<Long> = DefaultRedisScript(
        """
        if redis.call('GET', KEYS[1]) == ARGV[1] then
          return redis.call('DEL', KEYS[1])
        else
          return 0
        end
        """.trimIndent(),
        Long::class.java,
    )

    fun <T> withLock(name: String, lockAtMostFor: Duration, block: () -> T): T? {
        val key = "scheduler:lock:$name"
        val token = UUID.randomUUID().toString()
        val acquired: Boolean
        try {
            acquired = redisTemplate.opsForValue().setIfAbsent(key, token, lockAtMostFor) ?: false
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
            // CAD release — only delete the key if it still holds our token.
            // Returns 1 if deleted, 0 if the key expired or another process
            // re-acquired it (overrun case). Either way the next scheduler
            // tick can proceed safely.
            val released = runCatching {
                redisTemplate.execute(releaseScript, listOf(key), token)
            }.getOrNull()
            if (released == 0L) {
                log.warn(
                    "Lock {} no longer held our token at release time — TTL likely expired " +
                        "during run; another instance may have acquired it",
                    name,
                )
            }
        }
    }
}
