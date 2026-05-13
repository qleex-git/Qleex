package com.qleex.notifications.unsubscribe

import com.qleex.common.security.HmacTokenPayload
import com.qleex.common.security.HmacTokenPayloadParser
import com.qleex.common.security.HmacTokenService
import com.qleex.common.security.HmacTokenVerifyResult
import com.qleex.retention.enums.SuppressionCategory
import org.springframework.stereotype.Service
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/**
 * Signs + verifies one-click unsubscribe tokens. Token structure (URL-safe base64 without
 * padding) — pinned by the pre-refactor wire format, so tokens issued before this code
 * shipped continue to verify:
 *
 *     base64url("{userId}|{category}|{exp_epoch_seconds}|{nonce}") + "." + base64url(hmac)
 *
 * This service is a thin wrapper around [HmacTokenService] — the HMAC + base64 + expiry
 * primitive moved into `com.qleex.common.security` so the same shape can power email-revert
 * tokens, web-view-of-email URLs, and signed 54-ФЗ receipt URLs (per
 * `docs/plans/email-system.md` §1.4). Behaviour and wire format are byte-identical to the
 * previous monolithic implementation; only the internal composition changed.
 *
 * Choices:
 *  - HMAC-SHA256 over the canonical "userId|category|exp|nonce" string. Stripe-shaped, well-trodden.
 *  - `nonce` is a random 12-byte value — keeps two tokens for the same (user, category, exp)
 *    distinct so audit logs can record per-token actions without collisions.
 *  - 30-day default TTL. The `exp` claim is the only "is this current" check at verify time;
 *    we deliberately do NOT consult a server-side revocation list — leaked tokens have a 30-day
 *    blast radius which the suppression list bounds further (after one-click flip, the user is
 *    suppressed and re-clicking the same token simply re-applies the same opt-out idempotently).
 *  - Constant-time HMAC comparison guards against timing oracles (lives in [HmacTokenService]).
 */
@Service
class UnsubscribeTokenService(
    private val properties: UnsubscribeProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val tokenService = HmacTokenService(
        secret = properties.secret,
        parser = UnsubscribePayloadParser,
        clock = clock,
    )

    // Single seeded SecureRandom instance shared across `issue()` calls. SecureRandom is
    // thread-safe post-JDK 8 and reseeds itself; re-constructing on every nonce read
    // (the pre-refactor pattern) hit /dev/urandom on every call and discarded any pool
    // state accumulated by prior reads.
    private val rng = SecureRandom()

    fun issue(userId: UUID, category: SuppressionCategory): String {
        val exp = clock.instant().plus(properties.tokenTtlDays, ChronoUnit.DAYS)
        return tokenService.issue(
            UnsubscribePayload(
                userId = userId,
                category = category,
                expiresAt = Instant.ofEpochSecond(exp.epochSecond),
                nonce = randomNonce(),
            ),
        )
    }

    fun verify(token: String): VerifyResult = when (val r = tokenService.verify(token)) {
        is HmacTokenVerifyResult.Valid -> VerifyResult.Valid(
            userId = r.payload.userId,
            category = r.payload.category,
            expiresAt = r.payload.expiresAt,
        )
        HmacTokenVerifyResult.Malformed -> VerifyResult.Malformed
        HmacTokenVerifyResult.Tampered -> VerifyResult.Tampered
        HmacTokenVerifyResult.Expired -> VerifyResult.Expired
    }

    private fun randomNonce(): String {
        val b = ByteArray(NONCE_LENGTH_BYTES)
        rng.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    /**
     * Public verify-result hierarchy preserved verbatim from the pre-refactor API so
     * existing callers (`UnsubscribeController`, future email-revert path) compile
     * unchanged.
     */
    sealed class VerifyResult {
        data class Valid(val userId: UUID, val category: SuppressionCategory, val expiresAt: Instant) : VerifyResult()
        object Malformed : VerifyResult()
        object Tampered : VerifyResult()
        object Expired : VerifyResult()
    }

    private companion object {
        const val NONCE_LENGTH_BYTES = 12
    }
}

/**
 * Canonical form: `userId|categoryName|expEpochSeconds|nonce`. Matches the pre-refactor
 * byte layout — any token issued before this class existed verifies against [parse]
 * unchanged.
 *
 * Note: `expiresAt` carries second-resolution precision (UNIX epoch seconds round-trip
 * through the canonical form). Callers receiving this via `VerifyResult.Valid.expiresAt`
 * get a second-truncated `Instant` even if the original `issue()` call used a clock with
 * nanosecond precision — consistent with the pre-refactor behaviour. Sub-second
 * comparison is not meaningful for token-lifetime logic.
 */
internal data class UnsubscribePayload(
    val userId: UUID,
    val category: SuppressionCategory,
    override val expiresAt: Instant,
    val nonce: String,
) : HmacTokenPayload {
    override fun toCanonical(): String =
        "$userId|${category.name}|${expiresAt.epochSecond}|$nonce"
}

internal object UnsubscribePayloadParser : HmacTokenPayloadParser<UnsubscribePayload> {
    override fun parse(canonical: String): UnsubscribePayload? {
        val fields = canonical.split("|")
        if (fields.size != 4) return null
        val userId = try { UUID.fromString(fields[0]) } catch (_: IllegalArgumentException) { return null }
        val category = try { SuppressionCategory.valueOf(fields[1]) } catch (_: IllegalArgumentException) { return null }
        val exp = fields[2].toLongOrNull() ?: return null
        return UnsubscribePayload(
            userId = userId,
            category = category,
            expiresAt = Instant.ofEpochSecond(exp),
            nonce = fields[3],
        )
    }
}
