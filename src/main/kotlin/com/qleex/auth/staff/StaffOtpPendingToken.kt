package com.qleex.auth.staff

import com.qleex.common.security.HmacTokenPayload
import com.qleex.common.security.HmacTokenPayloadParser
import java.time.Instant
import java.util.UUID

/**
 * Pre-auth token issued by staff-login **step 1** (email+password OK) and required by
 * **step 2** (email-OTP). It binds the two steps so the OTP endpoint can never mint tokens
 * without a prior successful password check — closing the OTP-alone bypass.
 *
 * Canonical form: `STAFF_OTP|userId|pwdChangedAtMillis|nonce|expEpochSec`
 *  - `purpose` (fixed `STAFF_OTP`) namespaces the token so it can't be cross-used.
 *  - `userId` — who passed step 1.
 *  - `pwdChangedAtMillis` — snapshot of the user's `passwordChangedAt` (0 if null). Step 2
 *    recomputes it; a password change between the steps invalidates the pending token.
 *  - `nonce` — distinguishes two tokens for the same (user, exp) so audit references don't collide.
 *
 * Signed/verified by a [com.qleex.common.security.HmacTokenService] whose secret is derived
 * from the JWT secret (distinct namespace, no extra prod secret). Stateless + short TTL;
 * single-use is enforced by the OTP itself (consumed on verify).
 */
data class StaffOtpPendingPayload(
    val userId: UUID,
    val passwordChangedAtMillis: Long,
    val nonce: String,
    /** Resolved second factor for step 2: `WEBAUTHN` (enrolled) or `EMAIL_OTP` (base). Advisory
     *  for the FE; the verify endpoints additionally re-check live enrollment state (fail-closed). */
    val mfaMethod: String,
    override val expiresAt: Instant,
) : HmacTokenPayload {
    override fun toCanonical(): String =
        "$PURPOSE|$userId|$passwordChangedAtMillis|$nonce|$mfaMethod|${expiresAt.epochSecond}"

    companion object {
        const val PURPOSE = "STAFF_OTP"
        const val METHOD_WEBAUTHN = "WEBAUTHN"
        const val METHOD_EMAIL_OTP = "EMAIL_OTP"
    }
}

object StaffOtpPendingPayloadParser : HmacTokenPayloadParser<StaffOtpPendingPayload> {
    override fun parse(canonical: String): StaffOtpPendingPayload? {
        val parts = canonical.split("|")
        if (parts.size != 6 || parts[0] != StaffOtpPendingPayload.PURPOSE) return null
        return try {
            StaffOtpPendingPayload(
                userId = UUID.fromString(parts[1]),
                passwordChangedAtMillis = parts[2].toLong(),
                nonce = parts[3],
                mfaMethod = parts[4],
                expiresAt = Instant.ofEpochSecond(parts[5].toLong()),
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
