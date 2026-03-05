package com.qleex.security

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.slf4j.MDC
import org.springframework.beans.factory.ObjectProvider
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse

class CorrelationIdFilterTest {

    private val meterRegistry = SimpleMeterRegistry()
    private val filter = CorrelationIdFilter(object : ObjectProvider<MeterRegistry> {
        override fun getObject(): MeterRegistry = meterRegistry
        override fun getObject(vararg args: Any?): MeterRegistry = meterRegistry
        override fun getIfAvailable(): MeterRegistry = meterRegistry
        override fun getIfUnique(): MeterRegistry = meterRegistry
        override fun iterator(): MutableIterator<MeterRegistry> = mutableListOf(meterRegistry).iterator()
    })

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

    @Test
    fun `strips log injection characters from X-Request-Id and increments metric`() {
        val req = MockHttpServletRequest("GET", "/api/v1/public/masters")
        req.addHeader("X-Request-Id", "evil\r\nX-Log: injected")
        val res = MockHttpServletResponse()
        var capturedRequestId: String? = null

        val chain = FilterChain { _, _ -> capturedRequestId = MDC.get("requestId") }
        filter.doFilter(req, res, chain)

        assertEquals("evilX-Log:injected", capturedRequestId)
        assertEquals("evilX-Log:injected", res.getHeader("X-Request-Id"))
        assertEquals(1.0, meterRegistry.counter("request_id_sanitized_total").count())
    }

    @Test
    fun `falls back to UUID when X-Request-Id sanitizes to blank`() {
        val req = MockHttpServletRequest("GET", "/api/v1/public/masters")
        req.addHeader("X-Request-Id", "!@#\$%^&*()")
        val res = MockHttpServletResponse()
        var capturedRequestId: String? = null

        val chain = FilterChain { _, _ -> capturedRequestId = MDC.get("requestId") }
        filter.doFilter(req, res, chain)

        assertNotNull(capturedRequestId)
        assertEquals(8, capturedRequestId!!.length)
        assertEquals(1.0, meterRegistry.counter("request_id_sanitized_total").count())
    }

    @Test
    fun `clean request ID does not increment sanitized metric`() {
        val req = MockHttpServletRequest("GET", "/api/v1/public/masters")
        req.addHeader("X-Request-Id", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
        val res = MockHttpServletResponse()

        filter.doFilter(req, res, FilterChain { _, _ -> })

        assertEquals(0.0, meterRegistry.counter("request_id_sanitized_total").count())
    }
}
