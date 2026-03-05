package com.qleex.security

import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.util.UUID

@Component
class CorrelationIdFilter(
    private val meterRegistryProvider: ObjectProvider<MeterRegistry>,
) : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val raw = request.getHeader("X-Request-Id")?.takeIf { it.isNotBlank() }
        val sanitized = raw?.let { LogSanitizer.sanitizeRequestId(it) }

        if (raw != null && sanitized != raw) {
            meterRegistryProvider.ifAvailable { it.counter("request_id_sanitized_total").increment() }
        }

        val requestId = sanitized?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().substring(0, 8)

        MDC.put("requestId", requestId)
        response.setHeader("X-Request-Id", requestId)
        try {
            filterChain.doFilter(request, response)
        } finally {
            MDC.clear()
        }
    }
}
