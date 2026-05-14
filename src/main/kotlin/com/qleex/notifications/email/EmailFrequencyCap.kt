package com.qleex.notifications.email

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import org.springframework.validation.annotation.Validated
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Per-user email frequency cap (plan §5.2). Enforces a sliding-window limit
 * on non-security email volume so a runaway scheduler / outbox-replay storm
 * / accidental loop can't blast a user's inbox before the operator notices.
 *
 * Why sliding-window not fixed-window: a fixed counter at the boundary
 * (e.g. "5 per UTC day") allows a 2× burst at the day-edge — 5 sends at
 * 23:59 + 5 at 00:01 = 10 in 2 minutes. A sliding-window counter blocks the
 * 6th send within a rolling 24h regardless of clock alignment, which is
 * what the user's inbox actually experiences.
 *
 * Storage: Redis sorted set per user, `email:freq:$userId`, score=epoch-ms,
 * member=delivery-id-string. `ZREMRANGEBYSCORE` evicts members older than
 * the longer 7d window before each `ZCARD`.
 *
 * **Security-class events bypass the cap.** A user MUST receive their OTP /
 * magic-link / password-change-alert / new-device-login regardless of the
 * cap state — these are integrity-critical and rate-limited at their own
 * issue points (OtpCodeService, RateLimitFilter). The bypass list is the
 * SECURITY_EVENT_TYPES constant below; new security templates added in
 * the future must be added there explicitly.
 *
 * Redis-degradation policy: fail-OPEN. A Redis blip means the cap can't
 * count and we'd block all transactional emails. Fail-open lets emails
 * flow; the `email.frequency.cap.checked{result=error}` counter signals
 * to ops that the cap isn't enforcing during the outage.
 *
 * Mirror of [EmailAbuseDetector]'s ZSET pattern (PR-8). Same Redis
 * conventions: env-prefixed key, TTL on the key matches the longest
 * window so empty keys evict naturally.
 */
@Service
class EmailFrequencyCap(
    private val redisTemplate: StringRedisTemplate,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    private val properties: EmailFrequencyCapProperties,
    @Value("\${app.environment:local}") private val environment: String = "local",
) {
    private val log = LoggerFactory.getLogger(EmailFrequencyCap::class.java)

    /**
     * Try to record an email send for [userId] under [eventType]. Returns
     * `true` when the send may proceed (under cap, OR security-class
     * bypass, OR cap disabled, OR Redis fail-open). Returns `false` ONLY
     * when the cap is enabled, the event is non-security, AND the user
     * is at or above one of the configured limits.
     *
     * Caller (typically [com.qleex.notifications.handler.BookingEmailSmsNotificationHandler])
     * invokes BEFORE the render+send pipeline. On `false` the caller
     * should persist a SKIPPED delivery row with a `result=cap_rejected`
     * metric so the operator surface still shows the attempted send.
     *
     * The [deliveryId] is recorded as the ZSET member — chosen because
     * it is unique per send attempt (the same outbox event replayed by
     * dedup short-circuits earlier in the pipeline, so duplicate
     * deliveryIds shouldn't reach this method).
     */
    fun tryAcquire(userId: UUID, eventType: String, deliveryId: UUID): Boolean {
        if (!properties.enabled) return true
        if (eventType.uppercase() in SECURITY_EVENT_TYPES) {
            meterRegistry.counter(
                "email.frequency.cap.checked",
                "result", "bypass_security",
                "category", eventType.uppercase(),
            ).increment()
            return true
        }
        return tryAcquireSliding(userId, eventType, deliveryId)
    }

    private fun tryAcquireSliding(userId: UUID, eventType: String, deliveryId: UUID): Boolean {
        val key = "$environment:email:freq:$userId"
        val now = clock.instant().toEpochMilli()
        val cutoff7d = now - WINDOW_7D_MS
        val cutoff24h = now - WINDOW_24H_MS

        return try {
            val zset = redisTemplate.opsForZSet()
            // Trim everything outside the longest window FIRST so subsequent
            // counts reflect the active sliding window only.
            zset.removeRangeByScore(key, 0.0, cutoff7d.toDouble())
            // Count entries inside the 24h sub-window — closer-spaced limit.
            val count24h = zset.count(key, cutoff24h.toDouble(), Double.POSITIVE_INFINITY) ?: 0L
            if (count24h >= properties.window24hMax) {
                emitRejected(eventType, "24h", count24h)
                return false
            }
            // Count entries inside the 7d window (post-trim).
            val count7d = zset.zCard(key) ?: 0L
            if (count7d >= properties.window7dMax) {
                emitRejected(eventType, "7d", count7d)
                return false
            }
            // Acquire: add the new send to the ZSET. TTL on the key matches
            // the longest window so eventually-empty keys evict naturally.
            zset.add(key, deliveryId.toString(), now.toDouble())
            redisTemplate.expire(key, Duration.ofMillis(WINDOW_7D_MS))
            meterRegistry.counter(
                "email.frequency.cap.checked",
                "result", "ok",
                "category", eventType.uppercase(),
            ).increment()
            true
        } catch (e: Exception) {
            // Fail-OPEN per KDoc rationale: a Redis blip must not block
            // transactional emails. The error counter signals to ops.
            meterRegistry.counter(
                "email.frequency.cap.checked",
                "result", "error",
                "category", eventType.uppercase(),
            ).increment()
            log.warn(
                "EmailFrequencyCap: redis error, failing open. userId={} eventType={} cause={}",
                userId, eventType, e.message,
            )
            true
        }
    }

    private fun emitRejected(eventType: String, window: String, count: Long) {
        meterRegistry.counter(
            "email.frequency.cap.rejected",
            "category", eventType.uppercase(),
            "window", window,
        ).increment()
        log.info(
            "EmailFrequencyCap: rejected userId-redacted eventType={} window={} count={}",
            eventType, window, count,
        )
    }

    companion object {
        private val WINDOW_24H_MS = Duration.ofDays(1).toMillis()
        private val WINDOW_7D_MS = Duration.ofDays(7).toMillis()

        /**
         * Event types that BYPASS the frequency cap. These are integrity-
         * critical (the user MUST receive them regardless of inbox volume)
         * and are rate-limited at their own issue points. Adding a new
         * security email? Add it here AND verify the issue-point has its
         * own per-user rate limiter.
         *
         * Comparison is uppercase — enum names from `DomainEventType` and
         * `SyntheticEmailCategory` are already uppercase; string event
         * types from custom callers are uppercased on entry.
         */
        val SECURITY_EVENT_TYPES: Set<String> = setOf(
            "OTP",
            "MAGIC_LINK",
            "EMAIL_ADD_VERIFY",
            "EMAIL_CHANGE_VERIFY",
            "EMAIL_CHANGE_ALERT",
            "EMAIL_CHANGED_CONFIRMED",
            "EMAIL_REVERTED",
            "PASSWORD_CHANGED",
            "NEW_DEVICE_LOGIN",
            "ACCOUNT_DELETION_CONFIRMED",
            "DATA_EXPORT_READY",
            "SECURITY",
        )
    }
}

/**
 * `app.email.frequency-cap.*` — sliding-window per-user email cap.
 *
 * Defaults are safe (disabled, conservative limits). Operator opts in
 * per environment via `app.email.frequency-cap.enabled=true` after the
 * staged-rollout phase that populates baseline send-volume metrics — a
 * cap-without-baseline risks blocking legitimate transactional bursts
 * (e.g. a salon owner reassigning 10 bookings in one minute, each
 * firing booking-reassigned to a different client — which is fine, the
 * cap is per-CLIENT).
 *
 * The 5/24h + 15/7d defaults match plan §5.2 numbers. Tighter limits
 * for marketing-only categories belong in a follow-up PR alongside the
 * marketing config-set work in §11.
 */
@Validated
@ConfigurationProperties(prefix = "app.email.frequency-cap")
data class EmailFrequencyCapProperties(
    val enabled: Boolean = false,
    /** Max non-security emails per user per 24h sliding window. */
    val window24hMax: Long = 5,
    /** Max non-security emails per user per 7d sliding window. */
    val window7dMax: Long = 15,
)
