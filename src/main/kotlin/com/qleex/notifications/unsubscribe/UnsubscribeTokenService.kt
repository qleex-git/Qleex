package com.qleex.notifications.unsubscribe

import com.qleex.retention.enums.SuppressionCategory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Signs + verifies one-click unsubscribe tokens. Token structure (URL-safe base64 without
 * padding):
 *
 *     base64url("{userId}|{category}|{exp_epoch_seconds}|{nonce}") + "." + base64url(hmac)
 *
 * Choices:
 *  - HMAC-SHA256 over the canonical "userId|category|exp|nonce" string. Stripe-shaped, well-trodden.
 *  - `nonce` is a random 16-byte value — keeps two tokens for the same (user, category, exp)
 *    distinct so audit logs can record per-token actions without collisions.
 *  - 30-day default TTL. The `exp` claim is the only "is this current" check at verify time;
 *    we deliberately do NOT consult a server-side revocation list — leaked tokens have a 30-day
 *    blast radius which the suppression list bounds further (after one-click flip, the user is
 *    suppressed and re-clicking the same token simply re-applies the same opt-out idempotently).
 *  - Constant-time HMAC comparison guards against timing oracles in the verify path.
 */
@Service
class UnsubscribeTokenService(
    private val properties: UnsubscribeProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun issue(userId: UUID, category: SuppressionCategory): String {
        val expSec = clock.instant().plus(properties.tokenTtlDays, ChronoUnit.DAYS).epochSecond
        val nonce = randomNonce()
        val payload = "$userId|${category.name}|$expSec|$nonce"
        val sig = hmac(payload.toByteArray(Charsets.UTF_8))
        return base64url(payload.toByteArray(Charsets.UTF_8)) + "." + base64url(sig)
    }

    fun verify(token: String): VerifyResult {
        val parts = token.split(".")
        if (parts.size != 2) return VerifyResult.Malformed
        val payload = decodeBase64Url(parts[0]) ?: return VerifyResult.Malformed
        val sig = decodeBase64Url(parts[1]) ?: return VerifyResult.Malformed

        val expectedSig = hmac(payload)
        if (!constantTimeEquals(expectedSig, sig)) return VerifyResult.Tampered

        val payloadStr = String(payload, Charsets.UTF_8)
        val fields = payloadStr.split("|")
        if (fields.size != 4) return VerifyResult.Malformed

        val userId = try { UUID.fromString(fields[0]) } catch (_: Exception) { return VerifyResult.Malformed }
        val category = try { SuppressionCategory.valueOf(fields[1]) } catch (_: Exception) {
            return VerifyResult.Malformed
        }
        val exp = fields[2].toLongOrNull() ?: return VerifyResult.Malformed

        if (Instant.ofEpochSecond(exp).isBefore(clock.instant())) return VerifyResult.Expired
        return VerifyResult.Valid(userId, category, Instant.ofEpochSecond(exp))
    }

    private fun hmac(payload: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(properties.secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(payload)
    }

    private fun randomNonce(): String {
        val b = ByteArray(12)
        java.security.SecureRandom().nextBytes(b)
        return base64url(b)
    }

    private fun base64url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun decodeBase64Url(s: String): ByteArray? = try {
        Base64.getUrlDecoder().decode(s)
    } catch (_: Exception) {
        null
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].toInt() xor b[i].toInt())
        return r == 0
    }

    sealed class VerifyResult {
        data class Valid(val userId: UUID, val category: SuppressionCategory, val expiresAt: Instant) : VerifyResult()
        object Malformed : VerifyResult()
        object Tampered : VerifyResult()
        object Expired : VerifyResult()
    }
}
