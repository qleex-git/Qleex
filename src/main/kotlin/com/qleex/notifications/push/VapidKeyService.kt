package com.qleex.notifications.push

import com.interaso.webpush.VapidKeys
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.Base64

/**
 * Single source of truth for the parsed VAPID keypair.
 *
 * `app.push.web.public-key` / `private-key` hold the **canonical RFC 8292
 * raw base64url** form produced by `deploy/scripts/gen-vapid.sh` (and by
 * `npx web-push generate-vapid-keys`):
 *   - public  = 87-char base64url of the 65-byte uncompressed P-256 point
 *               (0x04 ‖ X ‖ Y) — this IS the browser `applicationServerKey`.
 *   - private = 43-char base64url of the 32-byte raw scalar.
 *
 * This is the format `VapidKeys.fromUncompressedBytes()` accepts — NOT
 * `VapidKeys.create()`, which expects X509 / PKCS8 wrappers and throws
 * `InvalidKeySpecException` on the raw form. (An earlier revision used
 * `create()`, which would have failed against every gen-vapid.sh key.)
 *
 * Because the stored public key is already the browser form, the only
 * subtlety is that it must NOT be double-wrapped; [applicationServerKeyBase64Url]
 * re-derives it from the parsed key so the value handed to the browser is
 * always the canonical 65-byte point, regardless of incidental padding.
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
        return runCatching { VapidKeys.fromUncompressedBytes(pub, priv) }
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

    /**
     * The uncompressed public key as base64url (no padding) — exactly what the
     * frontend feeds to `pushManager.subscribe({ applicationServerKey })`.
     * Null when no valid keypair is configured.
     */
    fun applicationServerKeyBase64Url(): String? =
        vapidKeys?.let { B64URL.encodeToString(it.applicationServerKey) }

    private companion object {
        val B64URL: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    }
}
