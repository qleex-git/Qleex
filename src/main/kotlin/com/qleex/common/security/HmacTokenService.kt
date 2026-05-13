package com.qleex.common.security

import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Generic HMAC-SHA256 signed-token primitive. Tokens are URL-safe base64 without padding:
 *
 *     base64url(canonical_payload_bytes) + "." + base64url(hmac_signature_bytes)
 *
 * The `canonical_payload_bytes` shape is owned by the [HmacTokenPayload] implementation —
 * a pipe-delimited (or any deterministic) string the payload serialises itself into. The
 * service is agnostic to the payload structure; it only signs + verifies + checks expiry.
 *
 * Design choices:
 *  - **HMAC-SHA256** — Stripe-shaped, well-trodden; 256-bit signature comfortably defeats
 *    forgery without rainbow-table risk.
 *  - **Constant-time signature comparison** (`MessageDigest.isEqual`) guards against timing
 *    oracles in the verify path.
 *  - **Stateless** — no server-side revocation list. The `exp` claim on the payload is the
 *    only "is this current" check. Callers needing single-use semantics layer that on top
 *    by tracking consumed tokens in their own store (e.g. `pending_email_changes` for the
 *    upcoming email-change-revert flow).
 *  - **Wire format pinned** — `base64url(payload).base64url(sig)`. Existing tokens issued
 *    by the pre-refactor `UnsubscribeTokenService` continue to verify because the payload
 *    canonicalisation, HMAC algorithm, and encoding all stay byte-identical post-refactor.
 *
 * Per-purpose tokens (unsubscribe, email-revert, web-view-of-email, 54-ФЗ receipt URL) each
 * instantiate a HmacTokenService<TheirPayload> with their own secret + payload+parser pair.
 * Secrets must be different per purpose so that a leak of one secret does not let an
 * attacker forge tokens in another namespace.
 */
class HmacTokenService<P : HmacTokenPayload>(
    private val secret: String,
    private val parser: HmacTokenPayloadParser<P>,
    private val clock: Clock = Clock.systemUTC(),
) {
    /**
     * Sign [payload] into a base64url token. Caller is responsible for filling `expiresAt`
     * on the payload (the service does not impose a TTL — each purpose has its own
     * lifetime).
     */
    fun issue(payload: P): String {
        val canonical = payload.toCanonical().toByteArray(Charsets.UTF_8)
        val sig = hmac(canonical)
        return base64url(canonical) + "." + base64url(sig)
    }

    /**
     * Verify [token] against the configured secret. Order: structural (2 parts), base64
     * decoding, HMAC equality, payload parse, expiry. The result is one of four cases —
     * Valid / Malformed / Tampered / Expired — never throws.
     *
     * `Malformed` vs `Tampered` boundary: once both segments base64-decode cleanly we move
     * to the HMAC check. An empty signature segment that decodes to empty bytes therefore
     * surfaces as `Tampered`, not `Malformed`. This intentional behaviour gives a uniform
     * response to "no real signature" vs "wrong secret".
     */
    fun verify(token: String): HmacTokenVerifyResult<P> {
        val parts = token.split(".")
        if (parts.size != 2) return HmacTokenVerifyResult.Malformed
        val payloadBytes = decodeBase64Url(parts[0]) ?: return HmacTokenVerifyResult.Malformed
        val sigBytes = decodeBase64Url(parts[1]) ?: return HmacTokenVerifyResult.Malformed

        val expectedSig = hmac(payloadBytes)
        if (!constantTimeEquals(expectedSig, sigBytes)) return HmacTokenVerifyResult.Tampered

        val canonical = String(payloadBytes, Charsets.UTF_8)
        val payload = parser.parse(canonical) ?: return HmacTokenVerifyResult.Malformed

        if (payload.expiresAt.isBefore(clock.instant())) return HmacTokenVerifyResult.Expired
        return HmacTokenVerifyResult.Valid(payload)
    }

    private fun hmac(data: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), HMAC_ALGORITHM))
        return mac.doFinal(data)
    }

    /**
     * Length-safe constant-time compare. Stripe-style: SHA-256 both inputs to a fixed
     * 32-byte length before the constant-time compare. Plain `MessageDigest.isEqual` on
     * different-length arrays short-circuits (post-JDK 9 semantics) and leaks the
     * expected-signature length via timing. Hashing first eliminates the length channel —
     * an attacker would need to find a SHA-256 collision on a 32-byte HMAC output to
     * exploit this, which is cryptographically infeasible.
     */
    private fun constantTimeEquals(expected: ByteArray, submitted: ByteArray): Boolean {
        val sha = MessageDigest.getInstance(SHA_256_ALGORITHM)
        val a = sha.digest(expected)
        sha.reset()
        val b = sha.digest(submitted)
        return MessageDigest.isEqual(a, b)
    }

    companion object {
        private const val HMAC_ALGORITHM = "HmacSHA256"
        private const val SHA_256_ALGORITHM = "SHA-256"

        internal fun base64url(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        internal fun decodeBase64Url(s: String): ByteArray? = try {
            Base64.getUrlDecoder().decode(s)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/**
 * Per-purpose payload contract. Implementations define a canonical serialisation (the
 * bytes that get HMAC-signed) and expose the expiry timestamp the service uses for the
 * lifetime check.
 *
 * Canonical form is typically pipe-delimited (`field1|field2|expSec|nonce`) but any
 * deterministic string works as long as `parse(toCanonical()) == this`. Implementations
 * should include a random nonce field so two tokens for the same logical (subject, expiry)
 * tuple differ — audit logs can then reference per-token actions without collisions.
 */
interface HmacTokenPayload {
    /** Bytes-to-sign. Must round-trip through the paired [HmacTokenPayloadParser]. */
    fun toCanonical(): String

    /** Wall-clock expiry — `Instant.isBefore(clock.now())` returns Expired at verify time. */
    val expiresAt: Instant
}

/**
 * Reverses [HmacTokenPayload.toCanonical]. Returns `null` for any structural defect; the
 * service maps that to `HmacTokenVerifyResult.Malformed`.
 */
interface HmacTokenPayloadParser<P : HmacTokenPayload> {
    fun parse(canonical: String): P?
}

/**
 * Four-state verify outcome. `Valid` carries the parsed payload so callers don't have to
 * re-parse; other states are zero-data sentinels.
 */
sealed interface HmacTokenVerifyResult<out P : HmacTokenPayload> {
    data class Valid<P : HmacTokenPayload>(val payload: P) : HmacTokenVerifyResult<P>
    data object Malformed : HmacTokenVerifyResult<Nothing>
    data object Tampered : HmacTokenVerifyResult<Nothing>
    data object Expired : HmacTokenVerifyResult<Nothing>
}
