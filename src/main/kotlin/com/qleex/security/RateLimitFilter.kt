// TODO: Migrate rate-limit state from in-memory Caffeine to Redis (Bucket4j-redis)
//  for correctness across multiple app instances. Current Caffeine cache is per-JVM only.
package com.qleex.security

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.time.Duration
import java.util.concurrent.TimeUnit

@Component
class RateLimitFilter(
    private val props: RateLimitProperties,
    private val clientIpResolver: ClientIpResolver,
    private val meterRegistry: MeterRegistry,
) : OncePerRequestFilter() {

    private val buckets: Cache<String, Bucket> by lazy {
        Caffeine.newBuilder()
            .maximumSize(props.maxBuckets)
            .expireAfterAccess(props.bucketTtlMinutes, TimeUnit.MINUTES)
            .build()
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        if (!props.enabled) {
            filterChain.doFilter(request, response)
            return
        }

        val ip = clientIpResolver.resolve(request)
        val path = request.requestURI
        val category = resolveCategory(path, request.method)
        val key = "$ip:$category"
        val bucket = buckets.get(key) { createBucket(category) }!!

        if (bucket.tryConsume(1)) {
            meterRegistry.counter("rate_limit_allowed_total", "category", category).increment()
            filterChain.doFilter(request, response)
        } else {
            meterRegistry.counter("rate_limit_blocked_total", "category", category).increment()
            response.status = 429
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.writer.write("""{"success":false,"data":null,"message":null,"error":"Too many requests","errorCode":"RATE_LIMITED"}""")
        }
    }

    // Rate-limit category taxonomy. Each category maps to a Bucket4j bandwidth.
    // Key = IP + category. Categories are mutually exclusive (first match wins).
    //
    // otp             | /auth/phone/request, /email/request, /telegram/intent | 5/min   | OTP generation abuse
    // staff_login     | /auth/staff/                                          | 5/15min | Staff brute-force prevention
    // verify          | any path containing /verify                           | 10/min  | OTP brute-force prevention
    // auth            | /auth/ (catch-all)                                    | 20/min  | General auth rate limit
    // webhook         | /webhooks/                                            | 300/min | Payment webhook throughput
    // card_bind       | /app/cards/bind                                       | 5/hr    | Sensitive card binding
    // card_ops        | /app/cards/ (catch-all)                               | 10/hr   | Card operations
    // booking_create  | POST /app/bookings                                    | 5/min   | Booking spam prevention
    // gift_card_check | /app/gift-cards/check                                 | 5/min   | Gift card enumeration
    // csv_export      | /admin/audit/export                                   | 1/hr    | Resource-intensive export
    // default         | everything else                                       | 100/min | Default
    private fun resolveCategory(path: String, method: String): String = when {
        path.startsWith("/api/v1/auth/phone/request") ||
            path.startsWith("/api/v1/auth/email/request") ||
            path.startsWith("/api/v1/auth/telegram/intent") -> "otp"
        path.startsWith("/api/v1/auth/staff/") -> "staff_login"
        path.contains("/verify") -> "verify"
        path.startsWith("/api/v1/auth/") -> "auth"
        path.startsWith("/api/v1/webhooks/") -> "webhook"
        path.startsWith("/api/v1/app/cards/bind") -> "card_bind"
        path.startsWith("/api/v1/app/cards") -> "card_ops"
        path == "/api/v1/app/bookings" && method == "POST" -> "booking_create"
        path == "/api/v1/app/gift-cards/check" -> "gift_card_check"
        path.startsWith("/api/v1/admin/audit/export") -> "csv_export"
        else -> "default"
    }

    private fun createBucket(category: String): Bucket {
        val bandwidth = when (category) {
            "otp" -> Bandwidth.builder().capacity(5).refillGreedy(5, Duration.ofMinutes(1)).build()
            "staff_login" -> Bandwidth.builder().capacity(5).refillGreedy(5, Duration.ofMinutes(15)).build()
            "verify" -> Bandwidth.builder().capacity(10).refillGreedy(10, Duration.ofMinutes(1)).build()
            "auth" -> Bandwidth.builder().capacity(20).refillGreedy(20, Duration.ofMinutes(1)).build()
            "webhook" -> Bandwidth.builder().capacity(300).refillGreedy(300, Duration.ofMinutes(1)).build()
            "card_bind" -> Bandwidth.builder().capacity(5).refillGreedy(5, Duration.ofHours(1)).build()
            "card_ops" -> Bandwidth.builder().capacity(10).refillGreedy(10, Duration.ofHours(1)).build()
            "booking_create" -> Bandwidth.builder().capacity(5).refillGreedy(5, Duration.ofMinutes(1)).build()
            "gift_card_check" -> Bandwidth.builder().capacity(5).refillGreedy(5, Duration.ofMinutes(1)).build()
            "csv_export" -> Bandwidth.builder().capacity(1).refillGreedy(1, Duration.ofHours(1)).build()
            else -> Bandwidth.builder().capacity(100).refillGreedy(100, Duration.ofMinutes(1)).build()
        }
        return Bucket.builder().addLimit(bandwidth).build()
    }
}
