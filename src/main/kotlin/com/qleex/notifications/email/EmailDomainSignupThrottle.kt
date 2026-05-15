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
 * PR-30 §9.2 — per-domain signup throttle. Adds a third defense layer
 * to the email-management anti-abuse stack alongside Turnstile (PR-8)
 * and [EmailAbuseDetector] (PR-8). The full chain at /add and
 * /change-request:
 *
 *   1. Turnstile — bots that can't solve CAPTCHA are out.
 *   2. EmailDomainSignupThrottle (THIS) — per-target-domain global cap;
 *      catches the case where an attacker spreads N+1 signups across
 *      N stolen accounts but uses one attacker-controlled domain
 *      (per-user detector misses this; per-domain throttle catches the
 *      cluster).
 *   3. EmailAbuseDetector — per-user 3-unique-targets-in-1h freeze;
 *      catches the case where one user iterates over many domains.
 *   4. Step-up auth (change-request only) — fresh JWT iat + Redis OTP
 *      marker; catches credential-replay against an established
 *      session.
 *
 * Threshold: [SIGNUPS_PER_DOMAIN_PER_HOUR] (10) requests per hour per
 * non-exempt domain. Corporate domains in [EXEMPT_DOMAINS] (gmail.com,
 * yandex.ru, mail.ru, outlook.com, etc.) bypass the cap because
 * thousands of legitimate users sign up daily — throttling them would
 * fire on every busy hour.
 *
 * Storage: Redis sorted set per domain. score=epoch-ms,
 * member=SHA-256(canonical-email). Same shape as [EmailAbuseDetector]
 * — keys are namespaced per environment so dev / staging / prod
 * don't share state. ZREMRANGEBYSCORE evicts members outside the
 * rolling 1h window before each ZCARD.
 *
 * Hash the local-part rather than storing plaintext — a Redis dump
 * does not surface PII. The hash collision rate over <10 entries per
 * key per hour is negligible.
 *
 * Redis-degradation policy: fail-OPEN. A Redis blip means the throttle
 * cannot count and we'd block legitimate users; the per-IP rate-limit
 * (RateLimitFilter, 10/h) and the per-user EmailAbuseDetector (3
 * unique targets) still cap damage. Counter
 * [METRIC_ERRORS] increments so ops correlates Redis health with
 * throttle effectiveness. Same fail-open posture as
 * EmailAbuseDetector.
 *
 * The exempt-domain list is hardcoded in this PR (top-20 consumer
 * domains). A follow-up PR may move it to an `email_domain_exemptions`
 * table per plan §9.2 — at v1 scale the hardcoded set is enough and a
 * DB-backed list adds a hot-path lookup with no operational benefit
 * (the set rarely changes).
 */
@Service
class EmailDomainSignupThrottle(
    private val redisTemplate: StringRedisTemplate,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @Value("\${app.environment:local}") private val environment: String = "local",
) {
    private val log = LoggerFactory.getLogger(EmailDomainSignupThrottle::class.java)

    /**
     * Records a signup attempt for [rawEmail]'s domain and throws
     * [BusinessRuleException] with [ErrorCode.EMAIL_DOMAIN_THROTTLED]
     * if the rolling-window count exceeds the threshold for a
     * non-exempt domain.
     *
     * Caller (EmailManagementController) invokes this BEFORE
     * EmailAbuseDetector — the per-domain key has lower cardinality
     * (one per domain vs one per user) so the cheaper check goes
     * first to avoid Redis work for the per-user detector when the
     * domain is already over-cap.
     *
     * **Multi-instance overshoot**: the four-step
     * ZREMRANGEBYSCORE → ZADD → EXPIRE → ZCARD pipeline is not atomic
     * across deployed instances. If N instances each see count =
     * threshold − 1 simultaneously, all N can succeed past the cap —
     * effective threshold can drift up to `threshold + (instanceCount − 1)`.
     * Accepted at v1 scale (single-instance + 1 hot-spare): bounded
     * over-shoot of ≤ 1 is preferable to a Lua-script pipeline that
     * adds Redis CPU on every signup. Matches [EmailAbuseDetector]'s
     * posture for the same reason. Revisit if instance count grows
     * past 2 or if the throttle becomes the primary defense (it is
     * the second layer of three).
     */
    fun recordAndCheck(rawEmail: String) {
        val domain = extractDomain(rawEmail) ?: return
        if (domain in EXEMPT_DOMAINS) {
            meterRegistry.counter(METRIC_CHECKED, "result", "exempt").increment()
            return
        }

        val key = "$environment:throttle:email:domain:$domain"
        val emailHash = sha256Url(canonicalForThrottle(rawEmail))
        val now = clock.instant().toEpochMilli()
        val cutoff = now - WINDOW_MS

        try {
            val zset = redisTemplate.opsForZSet()
            // Drop members outside the window BEFORE counting + adding.
            zset.removeRangeByScore(key, 0.0, cutoff.toDouble())
            // Same email retried — ZADD with same member updates score; counts as 1.
            zset.add(key, emailHash, now.toDouble())
            // TTL on the key matches the window so eventually-empty
            // keys don't leak forever.
            redisTemplate.expire(key, Duration.ofMillis(WINDOW_MS))

            val count = zset.zCard(key) ?: 0L
            meterRegistry.counter(METRIC_CHECKED, "result", "ok").increment()

            // Inclusive freeze on the threshold (the 10th attempt itself).
            // Most defensive interpretation matching the harm model:
            // 10 distinct addresses on one non-exempt domain in 1h is
            // a credential-stuffing / scraping cluster, not a legitimate
            // burst of signups.
            if (count >= SIGNUPS_PER_DOMAIN_PER_HOUR) {
                meterRegistry.counter(METRIC_THROTTLED, "domain_bucket", domainBucket(domain)).increment()
                log.warn(
                    "EmailDomainSignupThrottle: throttling domain={} after {} signups in {}h window",
                    domain, count, Duration.ofMillis(WINDOW_MS).toHours(),
                )
                throw BusinessRuleException(
                    "Слишком много регистраций с этого домена — попробуйте через час",
                    ErrorCode.EMAIL_DOMAIN_THROTTLED,
                )
            }
        } catch (e: BusinessRuleException) {
            throw e
        } catch (e: Exception) {
            // Fail-open per KDoc rationale.
            meterRegistry.counter(METRIC_ERRORS).increment()
            log.warn("EmailDomainSignupThrottle: redis error, failing open. cause={}", e.message)
        }
    }

    private fun extractDomain(rawEmail: String): String? {
        val normalized = rawEmail.trim().lowercase()
        val at = normalized.indexOf('@')
        if (at < 0 || at == normalized.length - 1) return null
        return normalized.substring(at + 1)
    }

    /**
     * Lowercase + trim + strip RFC 5233 sub-address. Mirrors
     * [EmailAbuseDetector.canonicalForAbuse] so the two detectors agree
     * on what "same address" means — a future drift in one of the two
     * canonicalizers would create the surprising case where the
     * per-domain throttle and per-user detector counted the same
     * signup differently.
     */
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

    /**
     * Bucket the domain for the metric tag rather than emitting raw
     * domain — high-cardinality tags blow up Prometheus storage. Three
     * buckets are enough to triage ("which class of domain spiked")
     * without cardinality cost. Operator drilling deeper goes to the
     * structured log line which carries the raw domain.
     */
    private fun domainBucket(domain: String): String = when {
        domain.endsWith(".ru") || domain.endsWith(".su") -> "ru_tld"
        domain.endsWith(".com") || domain.endsWith(".org") || domain.endsWith(".net") -> "global_tld"
        else -> "other"
    }

    companion object {
        const val SIGNUPS_PER_DOMAIN_PER_HOUR = 10L
        private val WINDOW_MS = Duration.ofHours(1).toMillis()

        const val METRIC_CHECKED = "email.domain_throttle.checked"
        const val METRIC_THROTTLED = "email.domain_throttle.throttled"
        const val METRIC_ERRORS = "email.domain_throttle.errors"

        /**
         * Top-20 consumer email domains by Russian-market signup share
         * (combining global + RU-domestic providers). Exempted because
         * thousands of legitimate users sign up daily — throttling
         * would false-positive on every busy hour.
         *
         * Adding a domain: any provider with >100 unique sign-ups
         * per day in production logs is a candidate. Removing a
         * domain: only if a provider becomes a known abuse vector
         * (extremely rare for these — they all have inbox-side abuse
         * controls of their own).
         *
         * Hardcoded for v1 simplicity. A follow-up PR may move to an
         * `email_domain_exemptions` table per plan §9.2 if the list
         * needs frequent updates.
         */
        val EXEMPT_DOMAINS: Set<String> = setOf(
            // Russian-market dominant providers
            "yandex.ru", "ya.ru", "yandex.com",
            "mail.ru", "list.ru", "bk.ru", "inbox.ru",
            "rambler.ru", "lenta.ru", "myrambler.ru",
            // Global consumer providers
            "gmail.com", "googlemail.com",
            "outlook.com", "hotmail.com", "live.com", "msn.com",
            "icloud.com", "me.com", "mac.com", "privaterelay.appleid.com",
            "proton.me", "protonmail.com",
            "mailbox.org",
            "yahoo.com", "yahoo.ru",
        )
    }
}
