package com.qleex.security

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

class RateLimitFilterTest {

    private lateinit var filter: RateLimitFilter

    @BeforeEach
    fun setUp() {
        filter = RateLimitFilter(enabled = true)
    }

    @Test
    fun `OTP endpoint returns 429 after 5 requests`() {
        repeat(5) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
            req.remoteAddr = "10.0.0.1"
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Request ${it + 1} should succeed")
        }

        val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
        req.remoteAddr = "10.0.0.1"
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status)
        assertTrue(res.contentAsString.contains("Too many requests"))
    }

    @Test
    fun `verify endpoint returns 429 after 10 requests`() {
        repeat(10) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/verify")
            req.remoteAddr = "10.0.0.2"
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Request ${it + 1} should succeed")
        }

        val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/verify")
        req.remoteAddr = "10.0.0.2"
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status)
    }

    @Test
    fun `auth endpoint returns 429 after 20 requests`() {
        repeat(20) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/refresh")
            req.remoteAddr = "10.0.0.20"
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Request ${it + 1} should succeed")
        }

        val req = MockHttpServletRequest("POST", "/api/v1/auth/refresh")
        req.remoteAddr = "10.0.0.20"
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status)
    }

    @Test
    fun `default endpoint passes at normal load`() {
        repeat(50) {
            val req = MockHttpServletRequest("GET", "/api/v1/public/masters")
            req.remoteAddr = "10.0.0.3"
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Request ${it + 1} should succeed")
        }
    }

    @Test
    fun `disabled filter passes all requests through`() {
        val disabled = RateLimitFilter(enabled = false)
        repeat(20) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
            req.remoteAddr = "10.0.0.99"
            val res = MockHttpServletResponse()
            disabled.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Request ${it + 1} should pass when disabled")
        }
    }

    @Test
    fun `different IPs have separate buckets`() {
        repeat(5) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
            req.remoteAddr = "10.0.0.4"
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
        }

        // 10.0.0.4 is exhausted, but 10.0.0.5 should still work
        val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
        req.remoteAddr = "10.0.0.5"
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(200, res.status)
    }
}
