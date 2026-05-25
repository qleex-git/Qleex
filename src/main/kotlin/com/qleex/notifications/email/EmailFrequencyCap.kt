package com.qleex.notifications.email

import io.micrometer.core.instrument.MeterRegistry
import jakarta.validation.constraints.Min
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript
import org.springframework.stereotype.Service
import org.springframework.validation.annotation.Validated
import java.time.Clock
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
            // PR-21 review-fix HIGH-1: atomic check-and-acquire via Lua so
            // two concurrent acquirers can't both observe `count = max-1` and
            // both proceed to ZADD, allowing the cap to overshoot. The
            // outbox processor's singleton Redis lock currently makes the
            // race a low-probability event, but a future second outbox-thread
            // pool or a non-handler caller would reopen it. Lua execution on
            // Redis runs the entire script as a single ZADD-blocking
            // operation — no other client can interleave commands.
            //
            // Returns: 0 = acquired, 1 = rejected by 24h cap, 2 = rejected by 7d cap.
            // KEYS[1] = ZSET key
            // ARGV[1] = now (ms), ARGV[2] = cutoff7d, ARGV[3] = cutoff24h,
            // ARGV[4] = window24hMax, ARGV[5] = window7dMax,
            // ARGV[6] = deliveryId, ARGV[7] = ttlMs
            val result = redisTemplate.execute(
                CAP_SCRIPT,
                listOf(key),
                now.toString(),
                cutoff7d.toString(),
                cutoff24h.toString(),
                properties.window24hMax.toString(),
                properties.window7dMax.toString(),
                deliveryId.toString(),
                WINDOW_7D_MS.toString(),
            )
            when (result) {
                0L -> {
                    meterRegistry.counter(
                        "email.frequency.cap.checked",
                        "result", "ok",
                        "category", eventType.uppercase(),
                    ).increment()
                    true
                }
                1L -> {
                    emitRejected(eventType, "24h")
                    false
                }
                2L -> {
                    emitRejected(eventType, "7d")
                    false
                }
                else -> {
                    // Unknown script return — fail-OPEN consistent with the
                    // catch branch below. Should never happen unless the script
                    // is altered without updating the return-value contract.
                    log.warn("EmailFrequencyCap: Lua returned unexpected value={}, failing open", result)
                    meterRegistry.counter(
                        "email.frequency.cap.checked",
                        "result", "error",
                        "category", eventType.uppercase(),
                    ).increment()
                    true
                }
            }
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

    /**
     * Stage 3 review (security MEDIUM) — clear the per-user ZSET on account
     * deletion. The set holds delivery timestamps for the past 7 days
     * (PII-adjacent: tells when emails were sent to the deleted user) and
     * would otherwise self-expire only after the next inactive 7d window.
     * Best-effort: Redis exception logged + dropped, deletion of the user
     * row must not block on Redis availability.
     *
     * Called from [com.qleex.users.AccountDeletionService.finalizeOne].
     */
    fun clearUser(userId: UUID) {
        try {
            redisTemplate.delete("$environment:email:freq:$userId")
        } catch (e: Exception) {
            meterRegistry.counter("email.frequency.cap.errors", "op", "clear_user").increment()
            log.warn("EmailFrequencyCap: failed to clear user ZSET for userId={}, cause={}", userId, e.message)
        }
    }

    private fun emitRejected(eventType: String, window: String) {
        meterRegistry.counter(
            "email.frequency.cap.rejected",
            "category", eventType.uppercase(),
            "window", window,
        ).increment()
        log.info(
            "EmailFrequencyCap: rejected userId-redacted eventType={} window={}",
            eventType, window,
        )
    }

    companion object {
        // PR-21 review-fix LOW-1: const for compile-time-computable Long.
        private const val WINDOW_24H_MS: Long = 24L * 60 * 60 * 1000
        private const val WINDOW_7D_MS: Long = 7L * 24 * 60 * 60 * 1000

        /**
         * PR-21 review-fix HIGH-1: atomic check-and-acquire on the user's
         * frequency-cap ZSET. Trims old entries, checks 24h then 7d caps,
         * ZADDs on success, all in one Redis-server-side operation. No
         * other client can interleave between the check and the add.
         *
         * Returns:
         *  - 0 = acquired (ZADD'd the deliveryId; caller may proceed)
         *  - 1 = rejected by 24h cap (ZSET unchanged)
         *  - 2 = rejected by 7d cap (ZSET unchanged)
         */
        private val CAP_SCRIPT: DefaultRedisScript<Long> = DefaultRedisScript(
            """
            local key = KEYS[1]
            local now = tonumber(ARGV[1])
            local cutoff7d = tonumber(ARGV[2])
            local cutoff24h = tonumber(ARGV[3])
            local window24hMax = tonumber(ARGV[4])
            local window7dMax = tonumber(ARGV[5])
            local member = ARGV[6]
            local ttlMs = tonumber(ARGV[7])

            redis.call('ZREMRANGEBYSCORE', key, 0, cutoff7d)
            local count24h = redis.call('ZCOUNT', key, cutoff24h, '+inf')
            if count24h >= window24hMax then return 1 end
            local count7d = redis.call('ZCARD', key)
            if count7d >= window7dMax then return 2 end
            redis.call('ZADD', key, now, member)
            redis.call('PEXPIRE', key, ttlMs)
            return 0
            """.trimIndent(),
            Long::class.java,
        )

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
         *
         * PR-21 review-fix MED-2: as of PR-21, this set is **defensive
         * only** — every existing security email is sent via
         * `OtpEmailService` / `LifecycleEmailService` / `NewDeviceLoginNotifier`,
         * which call `EmailDeliveryService.send()` directly and never reach
         * the [BookingEmailSmsNotificationHandler] cap gate. The bypass
         * exists for future handlers that may route security events through
         * `BookingEmailSmsNotificationHandler` (or any other caller of
         * `tryAcquire`). Operators will NOT see
         * `email.frequency.cap.checked{result=bypass_security}` samples in
         * Grafana from current security flows; absence of that metric is
         * not a bug.
         *
         * PR-21 review-fix MED-3: `internal` visibility — this is a
         * notifications-package contract, not a public API.
         */
        internal val SECURITY_EVENT_TYPES: Set<String> = setOf(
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
    /**
     * Max non-security emails per user per 24h sliding window.
     *
     * PR-21 review-fix HIGH-2: `@Min(1)` fails-fast at startup if an
     * operator sets this to 0 — `count >= max` would be `0 >= 0 = true`
     * on the first send, blocking ALL non-security emails globally with
     * no warning. The min of 1 is also the smallest sane value (a cap
     * of 1 = "at most one email per user per 24h").
     */
    @field:Min(1)
    val window24hMax: Long = 5,
    /**
     * Max non-security emails per user per 7d sliding window.
     * PR-21 review-fix HIGH-2: same min-1 boundary as window24hMax.
     */
    @field:Min(1)
    val window7dMax: Long = 15,
)
