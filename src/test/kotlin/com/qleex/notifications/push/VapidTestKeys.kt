package com.qleex.notifications.push

/**
 * A fixed, throwaway VAPID keypair in the SAME raw base64url form that
 * `deploy/scripts/gen-vapid.sh` / `npx web-push generate-vapid-keys` emit
 * (87-char uncompressed public point, 43-char raw private scalar) — the format
 * [VapidKeyService] must accept.
 *
 * NOT a production key (generated once for tests). Hardcoded rather than
 * generated per-run: deriving the raw scalar from a random `ECPrivateKey`'s
 * BigInteger was flaky (~1/256 the derived bytes did not round-trip through
 * `VapidKeys.fromUncompressedBytes`). A fixed web-push-format pair keeps the
 * push tests deterministic AND asserts the real ops key shape parses.
 */
object VapidTestKeys {

    const val PUBLIC = "BGydLk2SBqNKoWFCh3BHDG8t5R5LPP-kuFSSQCx6GYpqdx182axdP-D5QRFI-ra_6KNUsgkqadnwGwoFvh9NVnY"
    const val PRIVATE = "r0_5OPDdL5lnuVHiqV9EMbwvUd7dKFBw0tGNuVSpJXk"

    /** (publicKeyBase64Url, privateKeyBase64Url) in gen-vapid.sh's raw form. */
    fun rawPair(): Pair<String, String> = PUBLIC to PRIVATE
}
