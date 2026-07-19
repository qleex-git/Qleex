package com.qleex.notifications.push

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Base64

class VapidKeyServiceTest {

    private fun props(publicKey: String, privateKey: String) = WebPushProperties(
        enabled = true,
        web = WebPushProperties.WebConfig(enabled = true, publicKey = publicKey, privateKey = privateKey),
    )

    /**
     * The service must accept the raw gen-vapid.sh key form and expose the
     * 65-byte uncompressed public point (base64url) as the browser
     * `applicationServerKey`. Guards against reintroducing the create()/X509
     * assumption, which throws on the raw form.
     */
    @Test
    fun `parses raw gen-vapid keys and exposes the applicationServerKey`() {
        val (publicKey, privateKey) = VapidTestKeys.rawPair()
        val service = VapidKeyService(props(publicKey, privateKey))

        val out = service.applicationServerKeyBase64Url()
        requireNotNull(out) { "expected a key from valid raw VAPID material" }

        val decoded = Base64.getUrlDecoder().decode(out)
        assertEquals(65, decoded.size, "applicationServerKey must be the 65-byte uncompressed P-256 point")
        assertEquals(0x04.toByte(), decoded[0], "uncompressed EC point must start with 0x04")
        // The stored public key IS the browser form → round-trips unchanged.
        assertEquals(publicKey, out, "must return the canonical raw public key unchanged")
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
