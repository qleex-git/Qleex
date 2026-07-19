package com.qleex.notifications.push

import com.interaso.webpush.VapidKeys
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.Base64

/**
 * Single source of truth for the parsed VAPID keypair.
 *
 * `app.push.web.public-key` / `private-key` hold the **X509 / PKCS8** base64
 * strings — the format `com.interaso.webpush`'s `VapidKeys.create()` accepts
 * (and what its `getX509PublicKey()` / `getPkcs8PrivateKey()` exporters emit).
 *
 * The browser, however, cannot use the X509 wrapper: `pushManager.subscribe`
 * requires `applicationServerKey` to be the **raw uncompressed P-256 public
 * point** (65 bytes, base64url) — a different encoding. Returning the stored
 * X509 string straight to the client makes `subscribe()` reject the key, while
 * storing the uncompressed form instead makes the server-side `create()` throw
 * `InvalidKeySpecException`. The two encodings must be decoupled: this service
 * parses the stored keys once and exposes BOTH the [vapidKeys] (for signing)
 * and the browser-facing [applicationServerKeyBase64Url].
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
        return runCatching { VapidKeys.create(pub, priv) }
            .onFailure {
                log.error(
                    "Invalid VAPID keys (app.push.web.public-key/private-key must be X509/PKCS8 base64) " +
                        "— web push disabled: {}",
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
