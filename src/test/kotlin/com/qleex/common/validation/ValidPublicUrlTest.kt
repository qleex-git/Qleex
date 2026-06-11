package com.qleex.common.validation

import jakarta.validation.ConstraintValidatorContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class ValidPublicUrlTest {

    private val validator = PublicUrlValidator(
        "cdn.qleex.com,storage.yandexcloud.net,t.me,cdn.telegram.org",
        "qleex-prod-media",
    )
    private val ctx: ConstraintValidatorContext = mock()

    private fun valid(url: String?) = validator.isValid(url, ctx)

    // --- Valid URLs ---

    @Test
    fun `null is valid (optional field)`() {
        assertTrue(valid(null))
    }

    @Test
    fun `cdn qleex com is valid`() {
        assertTrue(valid("https://cdn.qleex.com/avatar.jpg"))
    }

    @Test
    fun `subdomain of allowed host is valid`() {
        assertTrue(valid("https://sub.cdn.qleex.com/a.png"))
    }

    @Test
    fun `t me is valid`() {
        assertTrue(valid("https://t.me/user.jpg"))
    }

    @Test
    fun `cdn telegram org is valid`() {
        assertTrue(valid("https://cdn.telegram.org/file/abc.jpg"))
    }

    // --- Yandex Object Storage: bucket-scoped path guard ---

    @Test
    fun `yandex storage URL in the configured bucket is valid`() {
        assertTrue(valid("https://storage.yandexcloud.net/qleex-prod-media/portfolio/original/u/abc.jpg"))
    }

    @Test
    fun `yandex storage URL in a different bucket is invalid`() {
        // The old hardcoded /qleex-media/ guard — must NOT pass now (real bucket is qleex-prod-media).
        assertFalse(valid("https://storage.yandexcloud.net/qleex-media/portfolio/abc.jpg"))
        assertFalse(valid("https://storage.yandexcloud.net/some-other-bucket/abc.jpg"))
    }

    @Test
    fun `yandex storage URL at bucket root without trailing slash is invalid`() {
        assertFalse(valid("https://storage.yandexcloud.net/qleex-prod-media"))
    }

    @Test
    fun `yandex storage host rejected when no bucket configured`() {
        val noBucket = PublicUrlValidator("storage.yandexcloud.net", "")
        assertFalse(noBucket.isValid("https://storage.yandexcloud.net/qleex-prod-media/a.jpg", ctx))
    }

    @Test
    fun `case-insensitive host matching`() {
        assertTrue(valid("https://CDN.QLEEX.COM/a.jpg"))
    }

    @Test
    fun `leading and trailing spaces are trimmed`() {
        assertTrue(valid("  https://cdn.qleex.com/a.jpg  "))
    }

    @Test
    fun `port 443 does not affect host matching`() {
        assertTrue(valid("https://cdn.qleex.com:443/a.png"))
    }

    // --- Invalid: wrong scheme or not in allowlist ---

    @Test
    fun `http scheme is invalid`() {
        assertFalse(valid("http://cdn.qleex.com/a.png"))
    }

    @Test
    fun `external domain not in allowlist is invalid`() {
        assertFalse(valid("https://evil.com/tracker.png"))
    }

    @Test
    fun `example com is invalid`() {
        assertFalse(valid("https://example.com/a.png"))
    }

    @Test
    fun `non-URL string is invalid`() {
        assertFalse(valid("not-a-url"))
    }

    @Test
    fun `https with empty host is invalid`() {
        assertFalse(valid("https://"))
    }

    // --- Invalid: private/reserved IPv4 ---

    @Test
    fun `loopback IPv4 is invalid`() {
        assertFalse(valid("https://127.0.0.1/a.png"))
    }

    @Test
    fun `private 192 168 is invalid`() {
        assertFalse(valid("https://192.168.1.1/a.png"))
    }

    @Test
    fun `private 10 x is invalid`() {
        assertFalse(valid("https://10.0.0.1/a.png"))
    }

    @Test
    fun `private 172 16 is invalid`() {
        assertFalse(valid("https://172.16.0.1/a.png"))
    }

    @Test
    fun `link-local 169 254 is invalid`() {
        assertFalse(valid("https://169.254.1.1/a.png"))
    }

    @Test
    fun `CGNAT 100 64 is invalid`() {
        assertFalse(valid("https://100.64.0.1/a.png"))
    }

    @Test
    fun `invalid IP literal is rejected`() {
        assertFalse(valid("https://999.999.999.999/a.png"))
    }

    // --- Invalid: private/reserved IPv6 ---

    @Test
    fun `IPv6 loopback is invalid`() {
        assertFalse(valid("https://[::1]/a.png"))
    }

    @Test
    fun `IPv6 ULA fd00 is invalid`() {
        assertFalse(valid("https://[fd00::1]/a.png"))
    }

    @Test
    fun `IPv6 ULA fc00 is invalid`() {
        assertFalse(valid("https://[fc00::1]/a.png"))
    }

    @Test
    fun `IPv6 link-local fe80 is invalid`() {
        assertFalse(valid("https://[fe80::1]/a.png"))
    }

    @Test
    fun `IPv6 loopback with port is invalid`() {
        assertFalse(valid("https://[::1]:443/a.png"))
    }

    // --- New strict policy tests ---

    @Test
    fun `userInfo credential injection is invalid`() {
        assertFalse(valid("https://user:pass@cdn.qleex.com/a.png"))
    }

    @Test
    fun `at-sign domain confusion is invalid`() {
        // URI.host resolves to evil.com, not cdn.qleex.com
        assertFalse(valid("https://cdn.qleex.com@evil.com/a.png"))
    }

    @Test
    fun `domain ending with allowlisted host is invalid`() {
        assertFalse(valid("https://cdn.qleex.com.evil.com/a.png"))
    }

    @Test
    fun `trailing dot in host is valid after normalisation`() {
        assertTrue(valid("https://cdn.qleex.com./a.png"))
    }

    @Test
    fun `uppercase HTTPS scheme is valid`() {
        assertTrue(valid("HTTPS://cdn.qleex.com/a.png"))
    }

    @Test
    fun `non-standard port 4443 is invalid`() {
        assertFalse(valid("https://cdn.qleex.com:4443/a.png"))
    }

    @Test
    fun `fragment in URL is invalid`() {
        assertFalse(valid("https://cdn.qleex.com/a.jpg#section"))
    }

    @Test
    fun `public IPv4 8 8 8 8 is invalid`() {
        assertFalse(valid("https://8.8.8.8/a.png"))
    }
}
