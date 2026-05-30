package com.qleex.auth.sender

import com.qleex.common.security.HmacTokenService
import com.qleex.common.security.HmacTokenVerifyResult
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Phone-change revert-token crypto, extracted verbatim from
 * [PhoneManagementService]: HMAC mint/verify + the SHA-256 hash stored in
 * `pending_phone_changes.revert_token_hash` for single-use lookup.
 *
 * Reuses the unsubscribe signing secret for revert-token signing — both share
 * the same operational rotation lifecycle and per-purpose namespacing is
 * already enforced by the payload structure (a phone token can only match a
 * `pending_phone_changes` row, never a `pending_email_changes` row, because
 * the DB lookup is per-table on the stored hash).
 *
 * Behaviour is identical to the pre-extraction inline crypto: same
 * [HmacTokenService] construction (secret + [PhoneRevertPayloadParser] +
 * clock), same nonce length, same ThreadLocal-cached digest.
 */
class PhoneRevertTokenService(
    secret: String,
    clock: Clock,
) {
    private val rng = SecureRandom()

    private val hmac = HmacTokenService(
        secret = secret,
        parser = PhoneRevertPayloadParser,
        clock = clock,
    )

    // ThreadLocal-cached MessageDigest avoids the JCA Provider-registry lock
    // on every mint / verify. Same pattern as EmailManagementService.
    private val sha256Cache: ThreadLocal<MessageDigest> =
        ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    /** A freshly-minted revert token: the opaque string handed to the user
     *  (via SMS link) plus the SHA-256 hash persisted for single-use lookup. */
    data class MintedRevertToken(val token: String, val tokenHash: String)

    /**
     * Mint a single-use revert token for [pendingId] expiring at [expiresAt].
     * Returns both the opaque token (to deliver) and its hash (to store).
     */
    fun mint(pendingId: UUID, expiresAt: Instant): MintedRevertToken {
        val payload = PhoneRevertPayload(pendingId, expiresAt, randomNonce())
        val token = hmac.issue(payload)
        return MintedRevertToken(token, hash(token))
    }

    /**
     * HMAC + expiry verification of a presented token (no DB lookup / consume).
     * Star-projected return: callers only branch on the Valid/Expired/Tampered/
     * Malformed shape and never read the (internal) payload.
     */
    fun verify(token: String): HmacTokenVerifyResult<*> = hmac.verify(token)

    /** SHA-256 of the token, matching the value stored at mint time. */
    fun hash(token: String): String {
        val digest = sha256Cache.get().digest(token.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun randomNonce(): String {
        val b = ByteArray(NONCE_LENGTH_BYTES)
        rng.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    private companion object {
        const val NONCE_LENGTH_BYTES = 12
    }
}
