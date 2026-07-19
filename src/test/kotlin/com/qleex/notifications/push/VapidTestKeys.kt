package com.qleex.notifications.push

import com.interaso.webpush.VapidKeys
import java.util.Base64

/**
 * Produces a VAPID keypair in the SAME raw base64url form that
 * `deploy/scripts/gen-vapid.sh` emits (87-char uncompressed public, 43-char
 * raw private scalar) — the format [VapidKeyService] must accept. Keeps the
 * push tests honest against the real ops key shape instead of the X509/PKCS8
 * exporters.
 */
object VapidTestKeys {

    private val B64URL: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()

    /** (publicKeyBase64Url, privateKeyBase64Url) in gen-vapid.sh's raw form. */
    fun rawPair(): Pair<String, String> {
        val k = VapidKeys.generate()
        val public = B64URL.encodeToString(k.applicationServerKey) // 65-byte uncompressed point
        val private = B64URL.encodeToString(rawScalar(k.privateKey.s.toByteArray()))
        return public to private
    }

    /** Normalise a BigInteger two's-complement encoding to the fixed 32-byte P-256 scalar. */
    private fun rawScalar(twosComplement: ByteArray): ByteArray {
        // Drop a leading 0x00 sign byte if present, then left-pad to 32 bytes.
        val stripped = if (twosComplement.size == 33 && twosComplement[0].toInt() == 0) {
            twosComplement.copyOfRange(1, 33)
        } else {
            twosComplement
        }
        return if (stripped.size == 32) stripped else ByteArray(32 - stripped.size) + stripped
    }
}
