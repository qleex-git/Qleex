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
    fun `behind nginx XFF picks first public IP`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Forwarded-For", "203.0.113.1, 10.0.0.1")
        assertEquals("203.0.113.1", resolver.resolve(req))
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

    @Test
    fun `Forwarded header RFC7239 is preferred over XFF`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("Forwarded", "for=203.0.113.5;proto=https")
        req.addHeader("X-Forwarded-For", "9.9.9.9")  // should be ignored
        assertEquals("203.0.113.5", resolver.resolve(req))
    }

    @Test
    fun `Forwarded header with quoted IPv6 bracket notation`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "127.0.0.1"
        req.addHeader("Forwarded", "for=\"[2001:db8::1]\"")
        assertEquals("2001:db8::1", resolver.resolve(req))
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

    @Test
    fun `CGN proxy reads XFF`() {
        val req = MockHttpServletRequest()
        req.remoteAddr = "100.64.0.1"  // CGN range — trusted
        req.addHeader("X-Forwarded-For", "203.0.113.9")
        assertEquals("203.0.113.9", resolver.resolve(req))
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
}
