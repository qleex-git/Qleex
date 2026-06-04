package com.qleex.security

import com.qleex.audit.AuditService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.servlet.FilterChain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

/** Phase 2c — staff IP allowlist. Covers disabled / non-staff-host / allow / log-only / enforce / XFF-spoof. */
class StaffIpAllowlistFilterTest {

    private val audit: AuditService = mock()

    private fun filter(allowlist: List<String> = emptyList(), enforce: Boolean = false): StaffIpAllowlistFilter {
        val props = IpSecurityProperties(staffIpAllowlist = allowlist, staffIpAllowlistEnforce = enforce)
        return StaffIpAllowlistFilter(props, ClientIpResolver(props), audit, SimpleMeterRegistry())
    }

    private fun req(host: String, remoteAddr: String, xff: String? = null): MockHttpServletRequest {
        val r = MockHttpServletRequest()
        r.addHeader("Host", host)
        r.remoteAddr = remoteAddr
        if (xff != null) r.addHeader("X-Forwarded-For", xff)
        return r
    }

    @Test
    fun `disabled when allowlist empty — passes through`() {
        val chain: FilterChain = mock()
        filter().doFilter(req("admin.qleex.com", "203.0.113.9"), MockHttpServletResponse(), chain)
        verify(chain).doFilter(any(), any())
    }

    @Test
    fun `non-staff host is never guarded`() {
        val chain: FilterChain = mock()
        filter(allowlist = listOf("10.8.0.0/24")).doFilter(req("qleex.com", "203.0.113.9"), MockHttpServletResponse(), chain)
        verify(chain).doFilter(any(), any())
    }

    @Test
    fun `staff host + IP in allowlist — passes through`() {
        val chain: FilterChain = mock()
        filter(allowlist = listOf("203.0.113.0/24")).doFilter(req("admin.qleex.com", "203.0.113.9"), MockHttpServletResponse(), chain)
        verify(chain).doFilter(any(), any())
    }

    @Test
    fun `staff host + IP not in allowlist + log-only — passes through but audits`() {
        val chain: FilterChain = mock()
        val res = MockHttpServletResponse()
        filter(allowlist = listOf("10.8.0.0/24"), enforce = false)
            .doFilter(req("support.qleex.com", "203.0.113.9"), res, chain)

        verify(chain).doFilter(any(), any()) // log-only does NOT block
        assertEquals(200, res.status)
        verify(audit).log(
            action = eq("STAFF_IP_BLOCKED"),
            actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(), ipAddress = eq("203.0.113.9"), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
    }

    @Test
    fun `staff host + IP not in allowlist + enforce — 403, chain not called`() {
        val chain: FilterChain = mock()
        val res = MockHttpServletResponse()
        filter(allowlist = listOf("10.8.0.0/24"), enforce = true)
            .doFilter(req("admin.qleex.com", "203.0.113.9"), res, chain)

        assertEquals(403, res.status)
        verify(chain, never()).doFilter(any(), any())
    }

    @Test
    fun `XFF spoof cannot bypass — direct connection resolves to remoteAddr, not the forged header`() {
        val chain: FilterChain = mock()
        val res = MockHttpServletResponse()
        // remoteAddr is a public, non-trusted-proxy address → XFF is ignored. Allowlist holds the
        // SPOOFED value but not the real remoteAddr → must still be blocked.
        filter(allowlist = listOf("1.2.3.4/32"), enforce = true)
            .doFilter(req("admin.qleex.com", remoteAddr = "203.0.113.9", xff = "1.2.3.4"), res, chain)

        assertEquals(403, res.status)
        verify(chain, never()).doFilter(any(), any())
    }
}
