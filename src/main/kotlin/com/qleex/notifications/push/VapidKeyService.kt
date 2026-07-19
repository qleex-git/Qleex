package com.qleex.notifications.push

import com.interaso.webpush.VapidKeys
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.util.Base64

/**
 * Single source of truth for the parsed VAPID keypair.
 *
 * `app.push.web.public-key` / `private-key` hold the **canonical RFC 8292 raw
 * base64url** form produced by `deploy/scripts/gen-vapid.sh` and
 * `npx web-push generate-vapid-keys`:
 *   - public  = 87-char base64url of the 65-byte uncompressed P-256 point
 *               (0x04 ‖ X ‖ Y) — this IS the browser `applicationServerKey`.
 *   - private = 43-char base64url of the 32-byte raw scalar.
 *
 * The keypair is reconstructed with plain JDK EC crypto rather than the
 * `com.interaso.webpush` string factories on purpose:
 *   - `VapidKeys.create()` only accepts X509/PKCS8 wrappers, not the raw form.
 *   - `VapidKeys.fromUncompressedBytes()` decodes the 32-byte private scalar as
 *     a **signed** BigInteger, so any key whose top bit is set (~50% of keys)
 *     is read as negative and rejected with "private key must be within the
 *     range [1, n-1]". That library bug made web-push/gen-vapid keys fail
 *     roughly half the time.
 * Building `ECPrivateKey` from `BigInteger(1, bytes)` (unsigned) sidesteps it
 * and works for 100% of valid keys. The parsed [vapidKeys] is then handed to
 * `WebPushService` for signing; [applicationServerKeyBase64Url] re-derives the
 * browser form so the client always gets the canonical 65-byte point.
 */
@Component
class VapidKeyService(private val properties: WebPushProperties) {

    private val log = LoggerFactory.getLogger(VapidKeyService::class.java)

    /** Parsed keypair, or null when keys are unset/malformed (web push then unavailable). */
    val vapidKeys: VapidKeys? by lazy { parse() }

    private fun parse(): VapidKeys? {
        val pub = properties.web.publicKey
        val priv = properties.web.privateKey
        if (pub.isBlank() || priv.isBlank()) return null
        return runCatching { buildVapidKeys(pub, priv) }
            .onFailure {
                log.error(
                    "Invalid VAPID keys (app.push.web.public-key / private-key must be the raw " +
                        "base64url form from deploy/scripts/gen-vapid.sh — 87-char public, 43-char " +
                        "private) — web push disabled: {}",
                    it.message,
                )
            }
            .getOrNull()
    }

    private fun buildVapidKeys(publicB64Url: String, privateB64Url: String): VapidKeys {
        val decoder = Base64.getUrlDecoder()
        val pubBytes = decoder.decode(publicB64Url)
        val privBytes = decoder.decode(privateB64Url)
        require(pubBytes.size == 65 && pubBytes[0].toInt() == 0x04) {
            "public key must be the 65-byte uncompressed P-256 point (0x04‖X‖Y)"
        }
        require(privBytes.size == 32) { "private key must be a 32-byte raw scalar" }

        val params = P256_PARAMS
        val kf = KeyFactory.getInstance("EC")
        val x = BigInteger(1, pubBytes.copyOfRange(1, 33))
        val y = BigInteger(1, pubBytes.copyOfRange(33, 65))
        val ecPublic = kf.generatePublic(ECPublicKeySpec(ECPoint(x, y), params)) as ECPublicKey
        // Unsigned — the whole reason we don't use the interaso string factory.
        val s = BigInteger(1, privBytes)
        val ecPrivate = kf.generatePrivate(ECPrivateKeySpec(s, params)) as ECPrivateKey
        return VapidKeys(ecPublic, ecPrivate)
    }

    /**
     * The uncompressed public key as base64url (no padding) — exactly what the
     * frontend feeds to `pushManager.subscribe({ applicationServerKey })`.
     * Null when no valid keypair is configured.
     */
    fun applicationServerKeyBase64Url(): String? =
        vapidKeys?.let { B64URL.encodeToString(it.applicationServerKey) }

    private companion object {
        val B64URL: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()

        /** NIST P-256 (secp256r1 / prime256v1) domain parameters, per RFC 8292 §2. */
        val P256_PARAMS: ECParameterSpec = AlgorithmParameters.getInstance("EC").run {
            init(ECGenParameterSpec("secp256r1"))
            getParameterSpec(ECParameterSpec::class.java)
        }
    }
}
