package com.qleex.notifications.transport.postbox

import org.springframework.stereotype.Component
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Validates the `X-Postbox-Signature: t={unix},v1={hex_hmac}` header attached to every
 * Postbox webhook POST by the Cloud Function bridge.
 *
 * The signature is `HMAC-SHA256(webhookSecret, "{t}.{body}")` — same shape as Stripe's webhook
 * signing scheme, so the verification logic is well-trodden and easy to reason about.
 *
 * What this guards (invariant 2 of the email plan):
 *  - **Forged events** — third party POSTing to our webhook URL without the secret. Without
 *    the secret they cannot produce a valid HMAC.
 *  - **Replay** — captured-and-replayed events. The `t` timestamp must be within ±5 minutes
 *    of wall-clock; older events get rejected even with a valid signature.
 *  - **Timing oracles** — HMAC comparison is constant-time (MessageDigest.isEqual on bytes).
 *
 * What this does NOT guard:
 *  - Replay within the 5-minute window. The receiver layer's idempotency table
 *    ([NotificationEmailWebhookDedup]) catches that.
 *  - Idempotency across an unrelated Postbox quirk (same event_key but different bodies).
 *    Same — the dedup table catches it; the signature check only confirms authenticity.
 */
@Component
class PostboxWebhookSignatureVerifier(
    private val properties: PostboxProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun verify(signatureHeader: String?, body: ByteArray): VerifyResult {
        if (signatureHeader.isNullOrBlank()) return VerifyResult.MissingHeader
        if (properties.webhookSecret.isBlank()) {
            return VerifyResult.MisconfiguredSecret
        }

        val parts = signatureHeader.split(",").mapNotNull {
            val (k, v) = it.trim().split("=", limit = 2).let { p -> if (p.size == 2) p[0] to p[1] else return@mapNotNull null }
            k to v
        }.toMap()

        val tStr = parts["t"] ?: return VerifyResult.MalformedHeader
        val v1 = parts["v1"] ?: return VerifyResult.MalformedHeader

        val t = tStr.toLongOrNull() ?: return VerifyResult.MalformedHeader

        val now = clock.instant().epochSecond
        if (abs(now - t) > REPLAY_WINDOW_SECONDS) {
            return VerifyResult.ReplayWindowExceeded
        }

        // Concatenate bytes directly to avoid the String round-trip ($t.${String(body)}).toByteArray()
        // which would re-encode a UTF-8 decoded string — harmless for ASCII-only bodies but
        // introduces a potential mismatch if the Cloud Function bridge ever sends binary content.
        val prefix = "$t.".toByteArray(Charsets.UTF_8)
        val payload = prefix + body
        val expected = hmacSha256(properties.webhookSecret.toByteArray(Charsets.UTF_8), payload)
        val provided = decodeHex(v1) ?: return VerifyResult.MalformedHeader

        // MessageDigest.isEqual is the canonical JDK-provided constant-time byte comparison.
        // Doing the same hand-rolled has bitten cryptographic codebases before (length-leaks,
        // JIT-time short-circuiting). Stay on the JDK helper.
        return if (MessageDigest.isEqual(expected, provided)) {
            VerifyResult.Valid(Instant.ofEpochSecond(t))
        } else {
            VerifyResult.SignatureMismatch
        }
    }

    private fun hmacSha256(key: ByteArray, payload: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_ALG)
        mac.init(SecretKeySpec(key, HMAC_ALG))
        return mac.doFinal(payload)
    }

    private fun decodeHex(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        return try {
            ByteArray(hex.length / 2) { i ->
                val high = Character.digit(hex[i * 2], 16)
                val low = Character.digit(hex[i * 2 + 1], 16)
                if (high < 0 || low < 0) return null
                ((high shl 4) or low).toByte()
            }
        } catch (_: Exception) {
            null
        }
    }

    sealed class VerifyResult {
        data class Valid(val timestamp: Instant) : VerifyResult()
        object MissingHeader : VerifyResult()
        object MalformedHeader : VerifyResult()
        object ReplayWindowExceeded : VerifyResult()
        object SignatureMismatch : VerifyResult()
        object MisconfiguredSecret : VerifyResult()
    }

    companion object {
        const val REPLAY_WINDOW_SECONDS: Long = 300L
        private const val HMAC_ALG: String = "HmacSHA256"
    }
}
