package com.qleex.auth.sender

import com.qleex.common.security.HmacTokenPayload
import com.qleex.common.security.HmacTokenPayloadParser
import java.time.Instant
import java.util.UUID

/**
 * Token payload for the phone-revert link sent via SMS to the OLD number.
 * Carries enough to identify the pending change WITHOUT exposing the new phone
 * number (the SMS body itself also avoids leaking the new number — see
 * `PhoneManagementController.attemptAlertSmsWithRetry`).
 *
 * Canonical form: `phone-revert|pendingId|expEpochSeconds|nonce`. The pending
 * row's hash of the full token (HMAC output, not the canonical) is stored in
 * `pending_phone_changes.revert_token_hash` so verifying a presented token =
 *   1. parse + verify HMAC via [com.qleex.common.security.HmacTokenService]
 *      (proves not tampered)
 *   2. look up `pending_phone_changes` by SHA-256 of the entire token string
 *   3. atomic UPDATE-RETURNING to consume single-use
 *
 * The [expiresAt] mirrors the row's `revert_expires_at` (anchored to old-phone
 * alert-sent-at). Two layers of expiry: the HMAC payload's `exp` (so a tampered-
 * but-fresh token from a different secret fails fast) AND the DB row's
 * `revert_expires_at` (so the window is enforced even if HMAC verification is
 * somehow bypassed).
 *
 * **Review M1 — domain separator.** The literal `phone-revert|` prefix in
 * [toCanonical] is the HMAC input's first field, so a token signed for
 * [com.qleex.notifications.email.EmailRevertPayload] (canonical
 * `pendingId|epoch|nonce`) cannot pass phone-revert HMAC verification even
 * though both share the same `UnsubscribeProperties.secret`. The parser
 * REQUIRES the literal prefix and rejects anything else — defence against
 * cross-surface token substitution that previously depended only on
 * per-table DB lookup. If a separate secret is provisioned later (e.g.
 * `app.phone.management.revert-secret`), the domain prefix stays for
 * defence-in-depth.
 */
internal data class PhoneRevertPayload(
    val pendingId: UUID,
    override val expiresAt: Instant,
    val nonce: String,
) : HmacTokenPayload {
    override fun toCanonical(): String =
        "$DOMAIN|$pendingId|${expiresAt.epochSecond}|$nonce"

    internal companion object {
        // Domain separator — first field of the canonical HMAC input. Must
        // match exactly in the parser (verification rejects on mismatch).
        // Changing this value rotates every issued token; do not edit in
        // place — add a new value + dual-accept on parse during cutover.
        const val DOMAIN = "phone-revert"
    }
}

internal object PhoneRevertPayloadParser : HmacTokenPayloadParser<PhoneRevertPayload> {
    override fun parse(canonical: String): PhoneRevertPayload? {
        val fields = canonical.split("|")
        // 4 fields after the domain prefix is added: [DOMAIN, pendingId, exp, nonce].
        if (fields.size != 4) return null
        if (fields[0] != PhoneRevertPayload.DOMAIN) return null
        val pendingId = try { UUID.fromString(fields[1]) } catch (_: IllegalArgumentException) { return null }
        val exp = fields[2].toLongOrNull() ?: return null
        val nonce = fields[3]
        // Defensive: reject empty nonce. The HMAC would fail-fast on any
        // empty-nonce input from a legitimate issuer (because [issue] never
        // produces one), but parsing the structure successfully and only
        // failing at HMAC verification is a wasted round-trip — explicit
        // structural rejection at the parser level is cheaper + clearer.
        if (nonce.isEmpty()) return null
        return PhoneRevertPayload(
            pendingId = pendingId,
            expiresAt = Instant.ofEpochSecond(exp),
            nonce = nonce,
        )
    }
}
