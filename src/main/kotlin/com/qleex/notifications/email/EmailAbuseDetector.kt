package com.qleex.notifications.email

import com.qleex.audit.AuditService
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
import java.util.UUID

/**
 * Behavioural abuse detection for the email-management surface (PR-8 of the
 * email-system plan §9.3). Today's only enforced pattern:
 *
 *  - **3+ unique target addresses by the same user within 1h** → reject the
 *    next request with [ErrorCode.EMAIL_ABUSE_FROZEN]; audit the event for
 *    forensic retention.
 *
 * Rationale: a legitimate user adds (or changes to) one email address per
 * session — typo recovery extends that to maybe two attempts. Three unique
 * addresses inside the cooldown window is a strong signal of credential-
 * stuffing or scraping the address-existence side-channel via the
 * `EMAIL_ALREADY_TAKEN` error. Per-user, NOT per-IP — a single attacker
 * controlling many IPs but one stolen account can't bypass this.
 *
 * Storage: Redis sorted set per user, score=epoch-ms, member=SHA-256 of the
 * normalised email address. We hash the address so a Redis dump or scan does
 * not surface plaintext PII. `ZREMRANGEBYSCORE` evicts members older than
 * the rolling 1h window before each `ZCARD`.
 *
 * Other §9.3 patterns (password-change-then-email-change, device-change-
 * then-email-change, /24 IP block bulk signups, disposable-domain blocklist)
 * are explicitly deferred — they require integration points that don't
 * exist yet (no password endpoint, no trusted_devices reverse-lookup, no
 * blocklist data). Kept the surface narrow so the realistic
 * scraping-via-add-email path is closed.
 */
@Service
class EmailAbuseDetector(
    private val redisTemplate: StringRedisTemplate,
    private val auditService: AuditService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @Value("\${app.environment:local}") private val environment: String = "local",
) {
    private val log = LoggerFactory.getLogger(EmailAbuseDetector::class.java)

    /**
     * Records an add-email or change-email request and throws if the user has
     * exceeded the unique-target threshold inside the rolling window. Caller
     * (`EmailManagementController`) invokes BEFORE the OTP send so a frozen
     * user does not consume an OTP slot or an email-quota tick.
     *
     * Redis-degradation policy: fail-OPEN. A Redis blip means the detector
     * cannot count and we'd block legitimate users; the per-IP rate-limit
     * (10/h) still caps damage. Counter `email.abuse.detector.errors`
     * increments so ops can correlate.
     */
    fun recordAndCheck(userId: UUID, rawEmail: String) {
        val key = "$environment:abuse:email:targets:$userId"
        // Plus-addressing normalisation. `alice+1@gmail.com` and `alice+2@gmail.com`
        // both deliver to alice@gmail.com on every major provider that supports
        // sub-addressing — without stripping the suffix an attacker scrapes the
        // EMAIL_ALREADY_TAKEN side-channel by enumerating tags and never trips
        // the threshold. Disposable-domain blocking is deferred (no blocklist
        // data) but this is a one-line defence with no external dependency.
        val emailHash = sha256Url(canonicalForAbuse(rawEmail))
        val now = clock.instant().toEpochMilli()
        val cutoff = now - WINDOW_MS

        try {
            val zset = redisTemplate.opsForZSet()
            // Drop members outside the window BEFORE counting + adding so the count
            // reflects only addresses targeted within the last hour.
            zset.removeRangeByScore(key, 0.0, cutoff.toDouble())
            // Same email retried — ZADD with the same member updates score; counts as 1.
            zset.add(key, emailHash, now.toDouble())
            // TTL on the key matches the window so eventually-empty keys don't leak.
            redisTemplate.expire(key, Duration.ofMillis(WINDOW_MS))

            val count = zset.zCard(key) ?: 0L
            meterRegistry.counter("email.abuse.detector.checked", "result", "ok").increment()

            // Plan §9.3 — "≥3 unique addresses" → freeze. We ZADD first so `count` reflects
            // the just-attempted address. Inclusive comparison freezes the 3rd attempt itself,
            // not the 4th — most defensive interpretation matching the harm model (anyone
            // touching 3 distinct targets in 1h is scraping, not typo-correcting).
            if (count >= UNIQUE_TARGETS_THRESHOLD) {
                meterRegistry.counter("email.abuse.detector.frozen", "scope", "user").increment()
                auditService.log(
                    action = "EMAIL_ABUSE_FROZEN",
                    actorId = userId,
                    entityType = "EMAIL",
                    // Mask the triggering email (consistent with EmailManagementService.maskEmail)
                    // so an audit dump doesn't carry plaintext addresses for forensic queries.
                    entityId = "uniqueTargets=$count",
                )
                log.warn(
                    "EmailAbuseDetector: freezing userId={} after {} unique addresses in {}h window",
                    userId, count, Duration.ofMillis(WINDOW_MS).toHours(),
                )
                throw BusinessRuleException(
                    "Слишком много попыток смены email — попробуйте через час",
                    ErrorCode.EMAIL_ABUSE_FROZEN,
                )
            }
        } catch (e: BusinessRuleException) {
            throw e
        } catch (e: Exception) {
            // Fail-open per KDoc rationale.
            meterRegistry.counter("email.abuse.detector.checked", "result", "error").increment()
            log.warn("EmailAbuseDetector: redis error, failing open. cause={}", e.message)
        }
    }

    private fun sha256Url(s: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /**
     * Lowercase + trim + strip RFC 5233 sub-address (`local+tag@domain` → `local@domain`).
     * Applied for the abuse-detector keying ONLY — the actual stored
     * `provider_user_id` keeps the user-supplied form because some niche providers
     * treat `+` as a literal local-part character. The detector cares about
     * "would these deliver to the same inbox", not "is this byte-identical".
     */
    private fun canonicalForAbuse(rawEmail: String): String {
        val normalized = rawEmail.trim().lowercase()
        val at = normalized.indexOf('@')
        if (at < 0) return normalized
        val local = normalized.substring(0, at)
        val domain = normalized.substring(at + 1)
        val plusIdx = local.indexOf('+')
        val canonicalLocal = if (plusIdx >= 0) local.substring(0, plusIdx) else local
        return "$canonicalLocal@$domain"
    }

    companion object {
        private const val UNIQUE_TARGETS_THRESHOLD = 3L
        private val WINDOW_MS = Duration.ofHours(1).toMillis()
    }
}
