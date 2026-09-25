package com.qleex.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest

class ClientIpResolverTest {

    private val resolver = ClientIpResolver(IpSecurityProperties())

    // ── Direct connection (public remoteAddr) — XFF must be ignored ──────────

    @Test
    fun `direct connection ignores XFF spoof`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "203.0.113.2"
        req.addHeader("X-Forwarded-For", "1.2.3.4")  // attacker-controlled header
        assertEquals("203.0.113.2", resolver.resolve(req))
    }

    // ── Behind nginx (remoteAddr = 127.0.0.1) ────────────────────────────────

    @Test
    fun `behind nginx XFF picks rightmost non-trusted IP`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Forwarded-For", "203.0.113.1, 10.0.0.1")
        assertEquals("203.0.113.1", resolver.resolve(req))
    }

    // F1 — nginx default appends remoteAddr to any incoming XFF. An attacker
    // sending `X-Forwarded-For: 1.2.3.4` from a real client at 5.6.7.8 produces
    // `1.2.3.4, 5.6.7.8` at the app. Rightmost-non-trusted returns the real
    // client (5.6.7.8). Leftmost-non-trusted (the previous behaviour) would
    // return the spoofed value.
    @Test
    fun `XFF spoof prepended by attacker is ignored — rightmost non-trusted wins`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Forwarded-For", "1.2.3.4, 5.6.7.8")
        assertEquals("5.6.7.8", resolver.resolve(req))
    }

    @Test
    fun `XFF spoof targeting loopback cannot reach test endpoint guard`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        // Attacker-supplied `127.0.0.1` is the leftmost; nginx appended the
        // real public client IP. We must NOT report `127.0.0.1` (which would
        // pass `isPrivateOrLoopback` in the SecurityConfig staging gate).
        req.addHeader("X-Forwarded-For", "127.0.0.1, 5.6.7.8")
        assertEquals("5.6.7.8", resolver.resolve(req))
    }

    @Test
    fun `XFF with multiple proxies — only rightmost non-trusted is returned`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        // Two trusted proxies appended, one public client. Walking right-to-left:
        // 192.168.1.1 trusted, 10.0.0.1 trusted, 5.6.7.8 returned.
        req.addHeader("X-Forwarded-For", "5.6.7.8, 10.0.0.1, 192.168.1.1")
        assertEquals("5.6.7.8", resolver.resolve(req))
    }

    @Test
    fun `behind nginx XFF all private falls back to remoteAddr`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Forwarded-For", "10.0.0.2")
        assertEquals("127.0.0.1", resolver.resolve(req))
    }

    @Test
    fun `behind nginx XFF with port strips port`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Forwarded-For", "203.0.113.1:1234")
        assertEquals("203.0.113.1", resolver.resolve(req))
    }

    // nginx не выставляет `Forwarded` и не вычищает его → значение пишет клиент.
    @Test
    fun `client-supplied Forwarded header is ignored`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("Forwarded", "for=203.0.113.5;proto=https")
        req.addHeader("X-Forwarded-For", "9.9.9.9")
        assertEquals("9.9.9.9", resolver.resolve(req))
    }

    // Не-литерал в заголовке не должен ни уходить в DNS, ни становиться «IP».
    @Test
    fun `hostname in XFF is never returned as the client IP`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Forwarded-For", "attacker-controlled.example")
        assertEquals("127.0.0.1", resolver.resolve(req))
    }

    @Test
    fun `hostname is not a trusted proxy and is not in any CIDR`() {
        assertEquals(false, resolver.isTrustedProxy("localhost"))
        assertEquals(false, resolver.isInAnyCidr("localhost", listOf("127.0.0.0/8")))
    }

    @Test
    fun `X-Real-IP used when no XFF present`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Real-IP", "203.0.113.3")
        assertEquals("203.0.113.3", resolver.resolve(req))
    }

    // ── IPv6 ─────────────────────────────────────────────────────────────────

    @Test
    fun `IPv6 ULA in XFF is treated as trusted proxy and skipped`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Forwarded-For", "fd00::1")  // ULA — trusted proxy range
        // All IPs in XFF are trusted → falls back to remoteAddr
        assertEquals("127.0.0.1", resolver.resolve(req))
    }

    @Test
    fun `IPv6 public address in XFF is returned`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Forwarded-For", "2001:db8::1")
        assertEquals("2001:db8::1", resolver.resolve(req))
    }

    // ── CGN / carrier-grade NAT (100.64.0.0/10) ──────────────────────────────

    // CGN в РФ выдаётся абонентам напрямую — такой адрес клиент, а не прокси.
    @Test
    fun `CGN remoteAddr is a client, not a trusted proxy`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "100.64.0.1"
        req.addHeader("X-Forwarded-For", "203.0.113.9")
        assertEquals("100.64.0.1", resolver.resolve(req))
    }

    // ── stripPort ─────────────────────────────────────────────────────────────

    @Test
    fun `stripPort removes port from IPv4`() {
        assertEquals("1.2.3.4", resolver.stripPort("1.2.3.4:5678"))
    }

    @Test
    fun `stripPort removes port from IPv6 bracket notation`() {
        assertEquals("::1", resolver.stripPort("[::1]:8080"))
    }

    @Test
    fun `stripPort leaves bare IPv4 unchanged`() {
        assertEquals("1.2.3.4", resolver.stripPort("1.2.3.4"))
    }

    @Test
    fun `stripPort leaves bare IPv6 unchanged`() {
        assertEquals("2001:db8::1", resolver.stripPort("2001:db8::1"))
    }

    // ── resolveAllowingHeader ────────────────────────────────────────────────

    @Test
    fun `resolveAllowingHeader trusts custom header from a trusted-proxy connection`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1" // loopback — trusted
        req.addHeader("X-Qleex-Geo-IP", "203.0.113.50")
        assertEquals("203.0.113.50", resolver.resolveAllowingHeader(req, "X-Qleex-Geo-IP"))
    }

    @Test
    fun `resolveAllowingHeader ignores custom header from a public-IP connection`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "198.51.100.5" // public — not trusted
        req.addHeader("X-Qleex-Geo-IP", "8.8.8.8")
        // Falls through to standard resolve(), which returns remoteAddr because
        // the connection is not from a trusted proxy.
        assertEquals("198.51.100.5", resolver.resolveAllowingHeader(req, "X-Qleex-Geo-IP"))
    }

    @Test
    fun `resolveAllowingHeader falls through when header is blank`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Qleex-Geo-IP", "   ") // whitespace
        req.addHeader("X-Real-IP", "203.0.113.99")
        assertEquals("203.0.113.99", resolver.resolveAllowingHeader(req, "X-Qleex-Geo-IP"))
    }

    @Test
    fun `resolveAllowingHeader ignores a non-IP custom header value`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Qleex-Geo-IP", "not-an-ip")
        req.addHeader("X-Real-IP", "203.0.113.8")
        assertEquals("203.0.113.8", resolver.resolveAllowingHeader(req, "X-Qleex-Geo-IP"))
    }

    @Test
    fun `resolveAllowingHeader falls through when header is missing`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Real-IP", "203.0.113.7")
        assertEquals("203.0.113.7", resolver.resolveAllowingHeader(req, "X-Qleex-Geo-IP"))
    }
}
