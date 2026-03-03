package com.qleex.security

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

class CorrelationIdFilterTest {

    private val filter = CorrelationIdFilter()

    @Test
    fun `generates requestId when no X-Request-Id header`() {
        val req = MockHttpServletRequest("GET", "/api/v1/public/masters")
        val res = MockHttpServletResponse()
        var capturedRequestId: String? = null

        val chain = FilterChain { _, _ -> capturedRequestId = MDC.get("requestId") }
        filter.doFilter(req, res, chain)

        assertNotNull(capturedRequestId)
        assertEquals(8, capturedRequestId!!.length)
        assertEquals(capturedRequestId, res.getHeader("X-Request-Id"))
    }

    @Test
    fun `propagates existing X-Request-Id header`() {
        val req = MockHttpServletRequest("GET", "/api/v1/public/masters")
        req.addHeader("X-Request-Id", "custom-id-123")
        val res = MockHttpServletResponse()
        var capturedRequestId: String? = null

        val chain = FilterChain { _, _ -> capturedRequestId = MDC.get("requestId") }
        filter.doFilter(req, res, chain)

        assertEquals("custom-id-123", capturedRequestId)
        assertEquals("custom-id-123", res.getHeader("X-Request-Id"))
    }

    @Test
    fun `sets X-Request-Id response header`() {
        val req = MockHttpServletRequest("POST", "/api/v1/app/bookings")
        val res = MockHttpServletResponse()

        filter.doFilter(req, res, FilterChain { _, _ -> })

        assertNotNull(res.getHeader("X-Request-Id"))
    }

    @Test
    fun `clears MDC after request completes`() {
        val req = MockHttpServletRequest("GET", "/api/v1/public/masters")
        val res = MockHttpServletResponse()

        filter.doFilter(req, res, FilterChain { _, _ ->
            assertNotNull(MDC.get("requestId"))
        })

        assertNull(MDC.get("requestId"))
    }
}
