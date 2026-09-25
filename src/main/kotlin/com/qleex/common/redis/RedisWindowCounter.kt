package com.qleex.common.redis

import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import java.time.Duration

/**
 * Fixed-window counter: INCR and TTL arming in ONE server-side step.
 *
 * The former pattern — `increment(key)` then `if (count == 1L) expire(key, window)` —
 * is two round-trips. A Redis blip between them left the key with count=1 and NO
 * TTL; the count never hit 1 again, so the TTL was never re-armed and the limit
 * became permanent (rate-limit filter: an IP blocked from a category forever; chat:
 * a master unable to open dialogs forever). The script also re-arms a key that is
 * already missing its TTL, so keys leaked by the old code heal on the next hit.
 *
 * @return the counter value after this increment
 */
fun StringRedisTemplate.incrementInWindow(key: String, window: Duration): Long =
    execute(INCREMENT_IN_WINDOW, listOf(key), window.toMillis().toString()) ?: 1L

private val INCREMENT_IN_WINDOW: DefaultRedisScript<Long> = DefaultRedisScript(
    """
    local count = redis.call('INCR', KEYS[1])
    if redis.call('PTTL', KEYS[1]) < 0 then
      redis.call('PEXPIRE', KEYS[1], ARGV[1])
    end
    return count
    """.trimIndent(),
    Long::class.java,
)
