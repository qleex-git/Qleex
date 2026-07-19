package com.qleex.notifications.push

import com.interaso.webpush.VapidKeys
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Base64

class VapidKeyServiceTest {

    private fun props(publicKey: String, privateKey: String) = WebPushProperties(
        enabled = true,
        web = WebPushProperties.WebConfig(enabled = true, publicKey = publicKey, privateKey = privateKey),
    )

    /**
     * Regression guard for the X509-vs-applicationServerKey encoding bug: the
     * service MUST expose the raw uncompressed 65-byte public point (base64url),
     * NOT the stored X509 wrapper, or `pushManager.subscribe` rejects the key.
     */
    @Test
    fun `exposes browser applicationServerKey, not the X509 wrapper`() {
        val k = VapidKeys.generate()
        val service = VapidKeyService(props(k.x509PublicKey, k.pkcs8PrivateKey))

        val out = service.applicationServerKeyBase64Url()
        requireNotNull(out) { "expected a key" }

        val decoded = Base64.getUrlDecoder().decode(out)
        assertEquals(65, decoded.size, "applicationServerKey must be the 65-byte uncompressed P-256 point")
        assertEquals(0x04.toByte(), decoded[0], "uncompressed EC point must start with 0x04")
        assertNotEquals(k.x509PublicKey, out, "must NOT leak the X509 wrapper to the browser")
        assertArrayEquals(k.applicationServerKey, decoded, "must equal the library's applicationServerKey")
    }

    @Test
    fun `returns null when keys are blank`() {
        assertNull(VapidKeyService(WebPushProperties()).applicationServerKeyBase64Url())
    }

    @Test
    fun `returns null on malformed keys instead of throwing`() {
        val service = VapidKeyService(props(publicKey = "not-a-real-key", privateKey = "nope"))
        assertNull(service.applicationServerKeyBase64Url())
    }
}
