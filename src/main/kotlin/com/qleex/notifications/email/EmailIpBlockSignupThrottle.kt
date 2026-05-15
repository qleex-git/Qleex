package com.qleex.notifications.email

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.util.Base64

/**
 * PR-34 §9.3 row 4 — per-/24 IP-block bulk-signup throttle. Adds a fourth
 * defense layer to the email-management anti-abuse stack:
 *
 *   1. Turnstile (PR-8) — bots that can't solve CAPTCHA are out.
 *   2. EmailIpBlockSignupThrottle (THIS) — per-/24-IP-block cap; catches
 *      proxied bot-fleets or single-NAT attacker swarms that pass
 *      Turnstile (rented CAPTCHA-solvers, real-browser headless) but
 *      compound from the same network.
 *   3. EmailDomainSignupThrottle (PR-30) — per-target-domain global cap.
 *   4. EmailAbuseDetector (PR-8) — per-user 3-unique-targets-in-1h freeze.
 *   5. Step-up auth (change-request only).
 *
 * Threshold: [SIGNUPS_PER_IP_BLOCK_PER_HOUR] (20) requests per hour per
 * /24 IPv4 block (or per /48 IPv6 block — see [extractIpBlock]). The /24
 * rather than /32 covers the classic case of a NAT'd residential block,
 * a small-time bot herder using a /24 pool from a low-tier proxy
 * provider, and corporate-egress hairpinning. Going broader (e.g. /16)
 * would false-positive on Mobile-NAT egress (T-Mobile / Beeline can
 * route an entire metropolitan area through a single /16); going
 * narrower (/32) loses the cluster-detection signal entirely (one IP
 * per signup → no aggregation).
 *
 * Storage: Redis sorted set per /24. Same shape as [EmailDomainSignupThrottle]
 * — score=epoch-ms, member=SHA-256(canonical-email), eviction by score
 * window. Keys are namespaced per environment so dev / staging / prod
 * don't share state.
 *
 * Hash the email rather than store plaintext — a Redis dump does not
 * surface PII. Collision rate over <20 entries per key per hour is
 * negligible.
 *
 * Redis-degradation policy: fail-OPEN. A Redis blip means the throttle
 * cannot count and we'd block legitimate users; the per-IP rate-limit
 * (RateLimitFilter `email_mgmt_request`, 10/h per /32), the per-domain
 * throttle, and the per-user EmailAbuseDetector still cap damage.
 * Counter [METRIC_ERRORS] increments so ops correlates Redis health
 * with throttle effectiveness. Same fail-open posture as
 * EmailDomainSignupThrottle.
 *
 * IP unavailable: if the client IP cannot be resolved (malformed
 * X-Forwarded-For, null request) the throttle silently no-ops. Logging
 * a refusal in this case would be too noisy and the upstream filter
 * (RateLimitFilter) hard-fails on the same condition anyway.
 */
@Service
class EmailIpBlockSignupThrottle(
    private val redisTemplate: StringRedisTemplate,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @Value("\${app.environment:local}") private val environment: String = "local",
) {
    private val log = LoggerFactory.getLogger(EmailIpBlockSignupThrottle::class.java)

    /**
     * Records a signup attempt for [clientIp] and throws
     * [BusinessRuleException] with [ErrorCode.EMAIL_IP_BLOCK_THROTTLED]
     * if the rolling-window count for the IP's /24 (or /48 for IPv6)
     * exceeds the threshold.
     *
     * Caller (EmailManagementController) invokes this BETWEEN Turnstile
     * and EmailDomainSignupThrottle — the per-/24 key has lower
     * cardinality (a /24 covers 256 IPs vs one domain per signup), so
     * the cheaper Redis check goes first.
     *
     * **Multi-instance overshoot**: same caveat as
     * [EmailDomainSignupThrottle.recordAndCheck] — the four-step
     * ZREMRANGEBYSCORE → ZADD → EXPIRE → ZCARD pipeline is not atomic
     * across instances. Effective threshold can drift up to
     * `threshold + (instanceCount − 1)`. Accepted at v1 scale.
     */
    fun recordAndCheck(clientIp: String?, rawEmail: String) {
        val ipBlock = extractIpBlock(clientIp) ?: return
        val key = "$environment:throttle:email:ipblock:$ipBlock"
        val emailHash = sha256Url(canonicalForThrottle(rawEmail))
        val now = clock.instant().toEpochMilli()
        val cutoff = now - WINDOW_MS

        try {
            val zset = redisTemplate.opsForZSet()
            zset.removeRangeByScore(key, 0.0, cutoff.toDouble())
            zset.add(key, emailHash, now.toDouble())
            redisTemplate.expire(key, Duration.ofMillis(WINDOW_MS))

            val count = zset.zCard(key) ?: 0L
            meterRegistry.counter(METRIC_CHECKED, "result", "ok").increment()

            if (count >= SIGNUPS_PER_IP_BLOCK_PER_HOUR) {
                meterRegistry.counter(METRIC_THROTTLED, "family", ipFamily(ipBlock)).increment()
                log.warn(
                    "EmailIpBlockSignupThrottle: throttling ipBlock={} after {} signups in {}h window",
                    ipBlock, count, Duration.ofMillis(WINDOW_MS).toHours(),
                )
                throw BusinessRuleException(
                    "Слишком много регистраций с вашей сети — попробуйте через час",
                    ErrorCode.EMAIL_IP_BLOCK_THROTTLED,
                )
            }
        } catch (e: BusinessRuleException) {
            throw e
        } catch (e: Exception) {
            meterRegistry.counter(METRIC_ERRORS).increment()
            log.warn("EmailIpBlockSignupThrottle: redis error, failing open. cause={}", e.message)
        }
    }

    /**
     * Mask the client IP to its /24 (IPv4) or /48 (IPv6) prefix. Returns
     * null on malformed input — caller silently no-ops in that case.
     *
     *  - `192.168.0.123`  → `192.168.0`
     *  - `2001:db8::1`    → `2001:db8:0`  (first 3 hextets — /48)
     *  - `unknown` / null → null
     *
     * IPv6 /48 is the typical end-user delegation size (ARIN / RIPE
     * standard). Going to /64 would single-out individual devices in a
     * home network; going to /32 would aggregate entire ISPs.
     */
    internal fun extractIpBlock(clientIp: String?): String? {
        if (clientIp.isNullOrBlank()) return null
        val trimmed = clientIp.trim()
        if (trimmed.contains(':')) {
            // IPv6: take the first 3 hextets, normalising "::" zero-runs to a
            // single empty segment. We're not building a routing table — a
            // string-prefix grouping is enough to bucket attacker traffic.
            val expanded = expandIpv6Prefix(trimmed) ?: return null
            return expanded
        }
        // IPv4: first three octets.
        val parts = trimmed.split('.')
        if (parts.size != 4) return null
        if (parts.any { it.isEmpty() || it.toIntOrNull()?.let { v -> v in 0..255 } != true }) return null
        return "${parts[0]}.${parts[1]}.${parts[2]}"
    }

    private fun expandIpv6Prefix(ipv6: String): String? {
        val parts = ipv6.split("::", limit = 2)
        if (parts.size > 2) return null
        val head = parts[0].split(':').filter { it.isNotEmpty() }
        val tail = if (parts.size == 2) parts[1].split(':').filter { it.isNotEmpty() } else emptyList()
        if (head.size + tail.size > 8) return null
        // Only the first 3 hextets matter for /48 grouping; pad if "::" landed
        // before we got 3 segments.
        val first3 = (head + List(3) { "0" }).take(3)
        if (first3.any { !it.matches(IPV6_HEXTET_REGEX) }) return null
        return first3.joinToString(":") { it.lowercase() }
    }

    private fun ipFamily(ipBlock: String): String = if (ipBlock.contains(':')) "ipv6" else "ipv4"

    private fun canonicalForThrottle(rawEmail: String): String {
        val normalized = rawEmail.trim().lowercase()
        val at = normalized.indexOf('@')
        if (at < 0) return normalized
        val local = normalized.substring(0, at)
        val domain = normalized.substring(at + 1)
        val plusIdx = local.indexOf('+')
        val canonicalLocal = if (plusIdx >= 0) local.substring(0, plusIdx) else local
        return "$canonicalLocal@$domain"
    }

    private fun sha256Url(s: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    companion object {
        const val SIGNUPS_PER_IP_BLOCK_PER_HOUR = 20L
        private val WINDOW_MS = Duration.ofHours(1).toMillis()

        const val METRIC_CHECKED = "email.ip_block_throttle.checked"
        const val METRIC_THROTTLED = "email.ip_block_throttle.throttled"
        const val METRIC_ERRORS = "email.ip_block_throttle.errors"

        private val IPV6_HEXTET_REGEX = Regex("^[0-9a-fA-F]{1,4}$")
    }
}
