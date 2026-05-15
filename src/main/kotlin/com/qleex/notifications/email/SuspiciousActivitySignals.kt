package com.qleex.notifications.email

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * PR-36 §9.3 row 2 infrastructure — short-TTL Redis markers for
 * transient security signals consumed by multiple anti-abuse
 * detectors.
 *
 * Today the only signal is `last_new_device_login` (set by
 * [NewDeviceLoginNotifier], read by
 * [EmailManagementService.detectSuspiciousEmailAfterDeviceChange]).
 * Centralising the key format here means a future signal (e.g.,
 * §9.3 row similar patterns) can reuse the same shape without
 * scattering Redis-key strings across the codebase.
 *
 * Why Redis + short TTL rather than a DB column:
 *  - Every successful login publishes a NewDeviceLoginEvent. Writing
 *    a User-row column on every event would add a DB write to the
 *    auth hot path; the SET-with-EX is a single Redis round-trip.
 *  - The detection window (10 min per plan §9.3 row 2) is much shorter
 *    than the TTL (1h), so a transient signal that disappears with a
 *    Redis restart is acceptable — a missed-detection on a single
 *    rare event is preferable to slowing every login by ~5 ms.
 *  - Pure transient signal: no forensics value beyond the detector,
 *    no compliance need to persist.
 *
 * Fail-OPEN on Redis exception: the marker is best-effort. A Redis
 * blip means the detector silently misses the signal, but the rest
 * of the defence chain (turnstile / per-IP / per-domain / per-user)
 * is unaffected.
 */
@Service
class SuspiciousActivitySignals(
    private val redisTemplate: StringRedisTemplate,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @Value("\${app.environment:local}") private val environment: String = "local",
) {
    private val log = LoggerFactory.getLogger(SuspiciousActivitySignals::class.java)

    /**
     * Record the moment [userId] first signed in from a new device. Called
     * from [NewDeviceLoginNotifier] after the new-device-login email
     * ships. The TTL is intentionally LONGER than the detection window so
     * the key is reliably present for the full window even under clock
     * skew between writer and reader instances.
     */
    fun markNewDeviceLogin(userId: UUID) {
        try {
            val key = newDeviceKey(userId)
            redisTemplate.opsForValue().set(
                key,
                clock.instant().toEpochMilli().toString(),
                MARKER_TTL,
            )
        } catch (e: Exception) {
            meterRegistry.counter(METRIC_ERRORS, "op", "mark_new_device").increment()
            log.warn("SuspiciousActivitySignals: failed to mark new-device login for userId={}, cause={}", userId, e.message)
        }
    }

    /**
     * Return the [Instant] of the last new-device login for [userId], or
     * null if no marker is present (either never set, or expired, or
     * Redis is unavailable). Caller MUST tolerate null — fail-open posture.
     */
    fun lastNewDeviceLoginAt(userId: UUID): Instant? {
        val raw = try {
            redisTemplate.opsForValue().get(newDeviceKey(userId)) ?: return null
        } catch (e: Exception) {
            meterRegistry.counter(METRIC_ERRORS, "op", "read_new_device").increment()
            log.warn("SuspiciousActivitySignals: failed to read new-device marker for userId={}, cause={}", userId, e.message)
            return null
        }
        // Parse separately so a corrupted value (operator error / forgotten test
        // fixture) emits a distinct tag from a Redis I/O fault. An on-call
        // engineer chasing a spike in `op=read_new_device` should not be misled
        // into investigating Redis availability when the actual problem is data
        // corruption — review MED-1.
        return try {
            Instant.ofEpochMilli(raw.toLong())
        } catch (e: NumberFormatException) {
            meterRegistry.counter(METRIC_ERRORS, "op", "malformed_new_device").increment()
            log.warn("SuspiciousActivitySignals: malformed marker value for userId={}", userId)
            null
        }
    }

    private fun newDeviceKey(userId: UUID): String =
        "$environment:suspicious:last_device_change:$userId"

    companion object {
        // TTL > detection window so the key is reliably present across
        // the full window. 1h covers plan §9.3 row 2 (10-min detection)
        // and any future signal up to 60 min without re-tuning.
        private val MARKER_TTL: Duration = Duration.ofHours(1)
        const val METRIC_ERRORS = "email.suspicious_signals.errors"
    }
}
