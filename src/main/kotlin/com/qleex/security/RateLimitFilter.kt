package com.qleex.security

import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

@Component
class RateLimitFilter(
    @Value("\${app.rate-limit.enabled:true}") private val enabled: Boolean,
) : OncePerRequestFilter() {

    private val buckets = ConcurrentHashMap<String, Bucket>()

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        if (!enabled) {
            filterChain.doFilter(request, response)
            return
        }

        val ip = request.remoteAddr ?: "unknown"
        val path = request.requestURI
        val key = "$ip:${resolveCategory(path)}"
        val bucket = buckets.computeIfAbsent(key) { createBucket(path) }

        if (bucket.tryConsume(1)) {
            filterChain.doFilter(request, response)
        } else {
            response.status = 429
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.writer.write("""{"success":false,"data":null,"message":null,"error":"Too many requests","errorCode":"RATE_LIMITED"}""")
        }
    }

    private fun resolveCategory(path: String): String = when {
        path.startsWith("/api/v1/auth/phone/request") ||
            path.startsWith("/api/v1/auth/email/request") ||
            path.startsWith("/api/v1/auth/telegram/intent") -> "otp"
        path.contains("/verify") -> "verify"
        path.startsWith("/api/v1/auth/") -> "auth"
        path.startsWith("/api/v1/webhooks/") -> "webhook"
        else -> "default"
    }

    private fun createBucket(path: String): Bucket {
        val bandwidth = when (resolveCategory(path)) {
            "otp" -> Bandwidth.builder().capacity(5).refillGreedy(5, Duration.ofMinutes(1)).build()
            "verify" -> Bandwidth.builder().capacity(10).refillGreedy(10, Duration.ofMinutes(1)).build()
            "auth" -> Bandwidth.builder().capacity(20).refillGreedy(20, Duration.ofMinutes(1)).build()
            "webhook" -> Bandwidth.builder().capacity(300).refillGreedy(300, Duration.ofMinutes(1)).build()
            else -> Bandwidth.builder().capacity(100).refillGreedy(100, Duration.ofMinutes(1)).build()
        }
        return Bucket.builder().addLimit(bandwidth).build()
    }
}
