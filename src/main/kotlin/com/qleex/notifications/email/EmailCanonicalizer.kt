package com.qleex.notifications.email

import java.security.MessageDigest
import java.util.Base64

/**
 * Shared canonicalization + hashing for the three anti-abuse throttles:
 * [EmailAbuseDetector] (PR-8 per-user), [EmailDomainSignupThrottle]
 * (PR-30 per-domain), [EmailIpBlockSignupThrottle] (PR-34 per-/24).
 *
 * The three throttles MUST agree on what "same address" means — a
 * future drift between them would create the surprising case where the
 * per-user detector and per-domain throttle counted the same signup
 * differently (or skipped it). PR-32 + PR-34 reviews flagged the
 * duplication as a maintenance trap before a fourth throttle could
 * land; the extraction here pins the rule in one place.
 *
 * Canonicalization rules:
 *  - Trim whitespace.
 *  - Lowercase.
 *  - Strip RFC 5233 sub-address (the `+tag` suffix on the local part).
 *
 * Hashing:
 *  - SHA-256, URL-safe Base64 without padding. Matches what each
 *    throttle's Redis ZSET stored before the extraction.
 */
internal object EmailCanonicalizer {
    /**
     * Lowercase + trim + strip plus-addressing. A malformed address
     * (no `@`) returns the trimmed-lowercased form as-is so the caller
     * still hashes a stable value rather than throwing on bad input.
     */
    fun canonical(rawEmail: String): String {
        val normalized = rawEmail.trim().lowercase()
        val at = normalized.indexOf('@')
        if (at < 0) return normalized
        val local = normalized.substring(0, at)
        val domain = normalized.substring(at + 1)
        val plusIdx = local.indexOf('+')
        val canonicalLocal = if (plusIdx >= 0) local.substring(0, plusIdx) else local
        return "$canonicalLocal@$domain"
    }

    // ThreadLocal-cached MessageDigest — `MessageDigest.getInstance()`
    // goes through a synchronised JCA Provider registry on every call,
    // so the per-call lookup is a JVM-wide contention point. Three anti-
    // abuse throttles call this on every email send; one cached
    // instance per thread eliminates the lock without changing the
    // algorithm. `.reset()` is called after each use by the JCA
    // `MessageDigest.digest(bytes)` contract — confirmed safe to reuse
    // across calls. Audit-R4. Declared BEFORE first use per PR-40
    // review LOW-1 (top-to-bottom file ordering).
    private val MD_CACHE: ThreadLocal<MessageDigest> =
        ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    fun sha256Url(s: String): String {
        val digest = MD_CACHE.get().digest(s.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /**
     * Extract the domain portion of [rawEmail] (right of `@`), trimmed
     * and lowercased. Returns null on malformed input — no `@` or
     * empty domain. Three throttle/blocklist services use this for
     * keying / set lookup; behaviour kept identical across all three
     * so a future bug fix lands in one place.
     */
    fun extractDomain(rawEmail: String): String? {
        val normalized = rawEmail.trim().lowercase()
        val at = normalized.indexOf('@')
        if (at < 0 || at == normalized.length - 1) return null
        return normalized.substring(at + 1)
    }
}
