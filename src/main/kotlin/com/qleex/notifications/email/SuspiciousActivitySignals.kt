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

    /**
     * Append [geonameId] to the user's rolling "recent sign-in geos"
     * sorted set, trimmed to the last [SIGNIN_GEO_CLUSTER_SIZE]
     * **distinct** entries. Called by [NewDeviceLoginNotifier] on
     * every login where an nginx-resolved geoname is available.
     *
     * Semantics — "last 7 DISTINCT geos, not last 7 sign-in events":
     * `ZADD` with a previously-seen member updates the score (epoch-
     * ms) without consuming a new slot. So a user who visits Moscow
     * on day 1 and day 5 has a one-member cluster `{Moscow:day5}` —
     * the day-1 entry is silently overwritten. This is the right
     * shape for the detector: we care about "is this geo familiar?"
     * not "is this the user's Nth visit to this geo?". A future
     * developer expecting per-event accumulation should NOT change
     * the semantics — that would normalise long-haul attacker geos
     * after only 7 sign-ins.
     *
     * Best-effort: Redis exception silently dropped (the next login
     * refreshes the cluster). Plan §9.5.
     */
    fun recordSignInGeo(userId: UUID, geonameId: Long) {
        try {
            val key = signInGeoKey(userId)
            val zset = redisTemplate.opsForZSet()
            // ZADD with current epoch-ms as score so the rolling window
            // trims oldest-first via ZREMRANGEBYRANK. Member is the
            // geoname-id as a string (cardinality is small — Russia has
            // ~1.5k populated cities — but a Set<Long> wrapper is too
            // much ceremony for what's essentially a small fingerprint
            // ring).
            zset.add(key, geonameId.toString(), clock.instant().toEpochMilli().toDouble())
            // Keep only the last SIGNIN_GEO_CLUSTER_SIZE entries — drops
            // by lowest score (oldest sign-in) until size <= 7.
            //
            // Non-atomic trim: ZADD + ZCARD + ZREMRANGEBYRANK are three
            // separate Redis commands. Under two concurrent logins for
            // the same user, both can ZADD before either reads ZCARD,
            // and the cluster can transiently end up at 6 or 8 entries
            // instead of 7. Accepted at v1 scale — a one-off size drift
            // does not change the security signal (the detector compares
            // SET membership, not ordering). A Lua-script atomic
            // ZADD+ZCARD+ZREMRANGEBYRANK would close the gap; defer until
            // monitoring shows concurrent-login collisions on the same
            // userId. PR-37 review MED-2.
            val size = zset.zCard(key) ?: 0L
            if (size > SIGNIN_GEO_CLUSTER_SIZE) {
                zset.removeRange(key, 0, size - SIGNIN_GEO_CLUSTER_SIZE - 1)
            }
            // Refresh TTL on every write so a regularly-active user
            // never sees their cluster expire mid-cycle. Inactive users'
            // clusters age out after 30d, which is the right tradeoff:
            // a user returning after a month-long absence triggers an
            // unfamiliar-geo alert on their NEXT login (cluster empty),
            // surfacing a "welcome-back, just checking it's you" signal
            // — useful for security UX.
            redisTemplate.expire(key, SIGNIN_GEO_TTL)
        } catch (e: Exception) {
            meterRegistry.counter(METRIC_ERRORS, "op", "record_geo").increment()
            log.warn("SuspiciousActivitySignals: failed to record sign-in geo for userId={}, cause={}", userId, e.message)
        }
    }

    /**
     * Return the set of geoname-ids seen in the user's last
     * [SIGNIN_GEO_CLUSTER_SIZE] sign-ins. Empty set means either a
     * brand-new user, an inactive returning user, or signals service
     * unavailable — caller MUST treat all three identically (fail-open
     * posture: an empty cluster cannot trigger unfamiliar-geo).
     */
    fun recentSignInGeos(userId: UUID): Set<Long> {
        return try {
            val raw = redisTemplate.opsForZSet().range(signInGeoKey(userId), 0, -1) ?: return emptySet()
            raw.mapNotNullTo(mutableSetOf()) { it.toLongOrNull() }
        } catch (e: Exception) {
            meterRegistry.counter(METRIC_ERRORS, "op", "read_geo").increment()
            log.warn("SuspiciousActivitySignals: failed to read sign-in geos for userId={}, cause={}", userId, e.message)
            emptySet()
        }
    }

    /**
     * Stage 3 review H2 — wipe both marker keys for [userId] on account
     * deletion. Called from
     * [com.qleex.users.AccountDeletionService.finalizeOne].
     *
     * Why this matters: `last_device_change` self-expires within an hour
     * (harmless), but `signin_geo` carries a 30-day TTL. Without explicit
     * cleanup, a UUID4 reissue (collision is ~10^-38 per assignment — but
     * also: any future "re-create with same external id" admin tool) would
     * inherit the previous user's familiar-geo cluster and suppress the
     * unfamiliar-geo detector for 30 days. Cheap one-call delete eliminates
     * the gap.
     *
     * Best-effort: a Redis exception is logged and dropped — deletion of
     * the user row must not block on Redis availability, the markers will
     * self-expire eventually anyway.
     */
    fun clearAllForUser(userId: UUID) {
        try {
            redisTemplate.delete(
                listOf(
                    newDeviceKey(userId),
                    signInGeoKey(userId),
                    identityDisconnectKey(userId),
                    burstAlertFiredKey(userId),
                ),
            )
        } catch (e: Exception) {
            meterRegistry.counter(METRIC_ERRORS, "op", "clear_user").increment()
            log.warn("SuspiciousActivitySignals: failed to clear markers for userId={}, cause={}", userId, e.message)
        }
    }

    /**
     * Stage 4 — record a disconnect event in a per-user sliding window.
     * Used by [IdentityManagementService] to detect "user is rapidly
     * removing all their identities" patterns that signal account-takeover.
     *
     * Storage: ZSET keyed `${env}:suspicious:identity_disconnect:${userId}`
     * with score = epoch-ms. Trimmed implicitly by [disconnectBurstCount]
     * which only counts entries with score > `now - windowMs`. TTL on the
     * key is the burst window itself — inactive users' rows age out fast.
     *
     * Best-effort: Redis exception logged + dropped. Missing the signal
     * downgrades the detector to silent — never affects the calling
     * disconnect's success path.
     */
    fun markIdentityDisconnect(userId: UUID, windowMs: Long) {
        try {
            val key = identityDisconnectKey(userId)
            val zset = redisTemplate.opsForZSet()
            val now = clock.instant().toEpochMilli()
            zset.add(key, java.util.UUID.randomUUID().toString(), now.toDouble())
            // Refresh the TTL to be slightly longer than the window so an
            // active user's entries don't expire mid-window.
            redisTemplate.expire(key, java.time.Duration.ofMillis(windowMs * 2))
        } catch (e: Exception) {
            meterRegistry.counter(METRIC_ERRORS, "op", "mark_identity_disconnect").increment()
            log.warn("SuspiciousActivitySignals: failed to mark identity disconnect for userId={}, cause={}", userId, e.message)
        }
    }

    /**
     * Returns the count of disconnect events for [userId] in the trailing
     * [windowMs] milliseconds. Trims older entries opportunistically as a
     * side-effect of the range query. Caller compares against the
     * configured burst threshold to decide whether to fire the audit/counter.
     *
     * Best-effort: returns 0 on Redis exception (detector silently misses
     * this user, same fail-open posture as the rest of this service).
     */
    fun disconnectBurstCount(userId: UUID, windowMs: Long): Long {
        return try {
            val key = identityDisconnectKey(userId)
            val cutoff = (clock.instant().toEpochMilli() - windowMs).toDouble()
            val zset = redisTemplate.opsForZSet()
            // Trim opportunistically — bounds key size even under abuse.
            zset.removeRangeByScore(key, 0.0, cutoff)
            zset.zCard(key) ?: 0L
        } catch (e: Exception) {
            meterRegistry.counter(METRIC_ERRORS, "op", "read_identity_disconnect").increment()
            log.warn("SuspiciousActivitySignals: failed to read disconnect burst for userId={}, cause={}", userId, e.message)
            0L
        }
    }

    /**
     * Stage 4 review K-H2 — "fire alert exactly once per burst window".
     * Returns true the first time the marker is set within [windowMs] for
     * [userId], false on subsequent calls until the TTL expires.
     *
     * Uses Redis SETNX (`setIfAbsent`) which is atomic. On Redis exception
     * returns false (fail-CLOSED for ops noise — better to skip the audit
     * than emit duplicates when Redis is flapping).
     */
    fun tryMarkBurstAlertFired(userId: UUID, windowMs: Long): Boolean {
        val key = burstAlertFiredKey(userId)
        return try {
            val set = redisTemplate.opsForValue().setIfAbsent(
                key,
                clock.instant().toEpochMilli().toString(),
                java.time.Duration.ofMillis(windowMs),
            )
            set == true
        } catch (e: Exception) {
            meterRegistry.counter(METRIC_ERRORS, "op", "burst_alert_fired").increment()
            log.warn("SuspiciousActivitySignals: failed to set burst-alert marker for userId={}, cause={}", userId, e.message)
            false
        }
    }

    private fun newDeviceKey(userId: UUID): String =
        "$environment:suspicious:last_device_change:$userId"

    private fun burstAlertFiredKey(userId: UUID): String =
        "$environment:suspicious:burst_alert_fired:$userId"

    private fun signInGeoKey(userId: UUID): String =
        "$environment:suspicious:signin_geo:$userId"

    private fun identityDisconnectKey(userId: UUID): String =
        "$environment:suspicious:identity_disconnect:$userId"

    companion object {
        // TTL > detection window so the key is reliably present across
        // the full window. 1h covers plan §9.3 row 2 (10-min detection)
        // and any future signal up to 60 min without re-tuning.
        private val MARKER_TTL: Duration = Duration.ofHours(1)
        const val METRIC_ERRORS = "email.suspicious_signals.errors"

        // PR-37 §9.5 — "last-7-sign-in cluster". Larger N would dilute
        // the unfamiliar-geo signal (a traveling user accumulates so
        // many cities that an attacker's geo is already "familiar");
        // smaller N would over-fire on legitimate trips. 7 covers a
        // commute + occasional travel without normalising long-haul
        // attack geos.
        const val SIGNIN_GEO_CLUSTER_SIZE = 7L
        // 30 days — long enough that a monthly traveler returning home
        // doesn't trigger "welcome back" repeatedly, short enough that
        // an inactive returning user does get the welcome-back signal.
        private val SIGNIN_GEO_TTL: Duration = Duration.ofDays(30)
    }
}
