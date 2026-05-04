package com.qleex.bot

import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Cross-pod leader election for Telegram long-poll loops (F46).
 *
 * Each pod tries to acquire a `bot:polling:{name}` lock via Redis `SET NX EX`.
 * The leader refreshes the TTL on a schedule. Token-scoped release (Lua
 * `GET == token then DEL`) prevents one pod from accidentally evicting
 * another's lock when its own work overran (canonical Redlock release —
 * same shape as the F6 fix).
 *
 * If Redis is unavailable, [isLeader] reports `false` to fail-closed and
 * avoid two pods both polling the bot. A solo deployment without Redis
 * should explicitly skip leader election by not invoking this bean (the
 * poller's default `isLeader = { true }` covers that case).
 */
@Component
class BotPollerLeaderElection(
    private val redisTemplate: StringRedisTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Stable token per JVM. Used as the lock value to scope release. */
    private val instanceToken: String = UUID.randomUUID().toString()

    /** Acquired-lock names for this instance. */
    private val held = ConcurrentHashMap.newKeySet<String>()

    /** Names this pod has registered for election. */
    private val registered = ConcurrentHashMap.newKeySet<String>()

    companion object {
        // Lock TTL must outlive the refresh interval AND the long-poll cycle
        // (25s timeout). 60s lease + 20s refresh leaves three refresh chances
        // before a slow pod loses its lease.
        private val LOCK_TTL: Duration = Duration.ofSeconds(60)

        // Lua script: only DEL if the value still matches our token. Atomic
        // on the Redis side, so a refresh window race cannot DEL a fresh
        // lock that another pod just acquired.
        private val RELEASE_SCRIPT = DefaultRedisScript(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long::class.java,
        )
    }

    /** Register a poller name for election. Idempotent. */
    fun register(name: String) {
        registered.add(name)
    }

    /** Returns true when THIS pod owns the leadership lock for [name]. */
    fun isLeader(name: String): Boolean {
        if (name !in registered) registered.add(name)
        return tryAcquireOrRefresh(name)
    }

    /** Background refresh — keeps held leases warm. */
    @Scheduled(fixedDelay = 20_000, initialDelay = 20_000)
    fun refreshLeases() {
        for (name in registered) {
            try {
                tryAcquireOrRefresh(name)
            } catch (e: Exception) {
                log.debug("Leader-election refresh failed for {}: {}", name, e.message)
            }
        }
    }

    private fun tryAcquireOrRefresh(name: String): Boolean {
        val key = lockKey(name)
        return try {
            // First-attempt acquire: SET NX EX
            val acquired = redisTemplate.opsForValue().setIfAbsent(key, instanceToken, LOCK_TTL) == true
            if (acquired) {
                held.add(name)
                log.info("Bot poller leadership ACQUIRED for {} (token={})", name, instanceToken.take(8))
                return true
            }
            // Already set by someone — refresh only if the value is still ours.
            val current = redisTemplate.opsForValue().get(key)
            if (current == instanceToken) {
                redisTemplate.expire(key, LOCK_TTL)
                held.add(name)
                true
            } else {
                if (held.remove(name)) {
                    log.warn("Bot poller leadership LOST for {} — another instance owns the lock", name)
                }
                false
            }
        } catch (e: Exception) {
            // Fail-closed: drop leadership claim if Redis is unreachable. Two
            // pods both reporting "not leader" is preferable to two pods both
            // reporting "leader" and racing the bot's getUpdates feed.
            log.warn("Leader election check failed for {}: {}", name, e.message)
            held.remove(name)
            false
        }
    }

    /**
     * Token-scoped release. Used on graceful shutdown to free the lease
     * sooner than its TTL — gives the next pod a faster handoff.
     */
    fun release(name: String) {
        if (held.remove(name)) {
            try {
                redisTemplate.execute(RELEASE_SCRIPT, listOf(lockKey(name)), instanceToken)
                log.info("Bot poller leadership released for {}", name)
            } catch (e: Exception) {
                log.warn("Leader-election release failed for {}: {}", name, e.message)
            }
        }
    }

    private fun lockKey(name: String): String = "bot:polling:$name"
}
