package com.qleex.auth.sender

import com.qleex.common.security.HmacTokenPayload
import com.qleex.common.security.HmacTokenPayloadParser
import java.time.Instant
import java.util.UUID

/**
 * Token payload for the phone-revert link sent via SMS to the OLD number.
 * Carries enough to identify the pending change WITHOUT exposing the new phone
 * number (masked in the SMS body too — see `PhoneManagementService.maskPhone`).
 *
 * Canonical form: `pendingId|expEpochSeconds|nonce`. The pending row's hash of the
 * full token (HMAC output, not the canonical) is stored in
 * `pending_phone_changes.revert_token_hash` so verifying a presented token =
 *   1. parse + verify HMAC via [com.qleex.common.security.HmacTokenService] (proves not tampered)
 *   2. look up `pending_phone_changes` by SHA-256 of the entire token string
 *   3. atomic UPDATE-RETURNING to consume single-use
 *
 * The [expiresAt] mirrors the row's `revert_expires_at` (anchored to old-phone
 * alert-sent-at). Two layers of expiry: the HMAC payload's `exp` (so a tampered-
 * but-fresh token from a different secret fails fast) AND the DB row's
 * `revert_expires_at` (so the window is enforced even if HMAC verification is
 * somehow bypassed).
 *
 * Structurally distinct from [com.qleex.notifications.email.EmailRevertPayload]
 * by purpose only — both share the same 3-field canonical shape. Cross-purpose
 * substitution is prevented by per-purpose secrets (the email-revert HMAC uses
 * the same [com.qleex.notifications.unsubscribe.UnsubscribeProperties.secret]
 * as the phone-revert HMAC; if these are ever rotated independently, swap the
 * secret used in [PhoneManagementService.revertTokenService] to a dedicated
 * `app.phone.management.revert-secret` to avoid token-reuse across surfaces).
 */
internal data class PhoneRevertPayload(
    val pendingId: UUID,
    override val expiresAt: Instant,
    val nonce: String,
) : HmacTokenPayload {
    override fun toCanonical(): String =
        "$pendingId|${expiresAt.epochSecond}|$nonce"
}

internal object PhoneRevertPayloadParser : HmacTokenPayloadParser<PhoneRevertPayload> {
    override fun parse(canonical: String): PhoneRevertPayload? {
        val fields = canonical.split("|")
        if (fields.size != 3) return null
        val pendingId = try { UUID.fromString(fields[0]) } catch (_: IllegalArgumentException) { return null }
        val exp = fields[1].toLongOrNull() ?: return null
        return PhoneRevertPayload(
            pendingId = pendingId,
            expiresAt = Instant.ofEpochSecond(exp),
            nonce = fields[2],
        )
    }
}
