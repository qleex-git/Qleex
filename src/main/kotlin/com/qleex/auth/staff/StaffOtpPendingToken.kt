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
 * Canonical form: `STAFF_OTP|userId|pwdChangedAtMillis|nonce|mfaMethod|emailIdentityId|expEpochSec`
 *  - `purpose` (fixed `STAFF_OTP`) namespaces the token so it can't be cross-used.
 *  - `userId` — who passed step 1.
 *  - `pwdChangedAtMillis` — snapshot of the user's `passwordChangedAt` (0 if null). Step 2
 *    recomputes it; a password change between the steps invalidates the pending token.
 *  - `nonce` — distinguishes two tokens for the same (user, exp) so audit references don't collide.
 *  - `mfaMethod` — resolved second factor (`WEBAUTHN` | `EMAIL_OTP`).
 *  - `emailIdentityId` — the UserAuthIdentity (provider=EMAIL) that step 1 matched and that the
 *    OTP was actually mailed to. Step 2's email-OTP verify keys the OTP lookup on THIS identity's
 *    `providerUserId`, never on an arbitrary verified email — so an account with more than one
 *    verified email can't verify against the wrong address (the "код неверный" class). Mirrors the
 *    client/master flow, which carries the typed email straight through request → verify.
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
    /** The EMAIL identity step 1 matched (== the address the OTP was mailed to). Step 2 resolves the
     *  OTP-lookup email from THIS identity, so multi-email accounts can't verify the wrong address. */
    val emailIdentityId: UUID,
    override val expiresAt: Instant,
) : HmacTokenPayload {
    override fun toCanonical(): String =
        "$PURPOSE|$userId|$passwordChangedAtMillis|$nonce|$mfaMethod|$emailIdentityId|${expiresAt.epochSecond}"

    companion object {
        const val PURPOSE = "STAFF_OTP"
        const val METHOD_WEBAUTHN = "WEBAUTHN"
        const val METHOD_EMAIL_OTP = "EMAIL_OTP"
    }
}

object StaffOtpPendingPayloadParser : HmacTokenPayloadParser<StaffOtpPendingPayload> {
    override fun parse(canonical: String): StaffOtpPendingPayload? {
        val parts = canonical.split("|")
        if (parts.size != 7 || parts[0] != StaffOtpPendingPayload.PURPOSE) return null
        return try {
            StaffOtpPendingPayload(
                userId = UUID.fromString(parts[1]),
                passwordChangedAtMillis = parts[2].toLong(),
                nonce = parts[3],
                mfaMethod = parts[4],
                emailIdentityId = UUID.fromString(parts[5]),
                expiresAt = Instant.ofEpochSecond(parts[6].toLong()),
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
