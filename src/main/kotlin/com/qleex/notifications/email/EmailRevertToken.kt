package com.qleex.notifications.email

import com.qleex.common.security.HmacTokenPayload
import com.qleex.common.security.HmacTokenPayloadParser
import java.time.Instant
import java.util.UUID

/**
 * Token payload for the email-revert link in the alert sent to the OLD inbox.
 * Carries enough to identify the pending change WITHOUT exposing the new email
 * address (masked in the alert body too — see `EmailManagementService.maskEmail`).
 *
 * Canonical form: `pendingId|expEpochSeconds|nonce`. The pending row's hash of the
 * full token (HMAC output, not the canonical) is stored in
 * `pending_email_changes.revert_token_hash` so verifying a presented token =
 *   1. parse + verify HMAC via [HmacTokenService] (proves not tampered)
 *   2. look up `pending_email_changes` by SHA-256 of the entire token string
 *   3. atomic UPDATE-RETURNING to consume single-use
 *
 * Per `docs/plans/email-system.md` §1.6 the [expiresAt] mirrors the row's
 * `revert_expires_at` (anchored to old-email alert-sent-at). Two layers of
 * expiry: the HMAC payload's `exp` (so a tampered-but-fresh token from a
 * different secret fails fast) AND the DB row's `revert_expires_at` (so the
 * window is enforced even if HMAC verification is somehow bypassed).
 */
internal data class EmailRevertPayload(
    val pendingId: UUID,
    override val expiresAt: Instant,
    val nonce: String,
) : HmacTokenPayload {
    override fun toCanonical(): String =
        "$pendingId|${expiresAt.epochSecond}|$nonce"
}

internal object EmailRevertPayloadParser : HmacTokenPayloadParser<EmailRevertPayload> {
    override fun parse(canonical: String): EmailRevertPayload? {
        val fields = canonical.split("|")
        if (fields.size != 3) return null
        val pendingId = try { UUID.fromString(fields[0]) } catch (_: IllegalArgumentException) { return null }
        val exp = fields[1].toLongOrNull() ?: return null
        return EmailRevertPayload(
            pendingId = pendingId,
            expiresAt = Instant.ofEpochSecond(exp),
            nonce = fields[2],
        )
    }
}
