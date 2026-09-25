package com.qleex.security

import com.qleex.common.redis.stubIncrementInWindow
import com.qleex.common.redis.verifyIncrementInWindow
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Unit tests for Redis-backed RateLimitFilter.
 *
 * Uses a fake in-memory counter map behind a mocked StringRedisTemplate
 * to simulate Redis INCR + EXPIRE semantics without requiring a live Redis.
 */
class RateLimitFilterTest {

    private lateinit var filter: RateLimitFilter
    private lateinit var redisTemplate: StringRedisTemplate

    /** Simple in-memory counter to simulate Redis INCR */
    private val counters = ConcurrentHashMap<String, Long>()

    @BeforeEach
    fun setUp() {
        counters.clear()
        redisTemplate = mock()
        redisTemplate.stubIncrementInWindow { key, _ -> counters.merge(key, 1L, Long::plus)!! }

        filter = RateLimitFilter(
            props = RateLimitProperties(enabled = true, maxBuckets = 100_000, bucketTtlMinutes = 15),
            clientIpResolver = ClientIpResolver(IpSecurityProperties()),
            meterRegistry = SimpleMeterRegistry(),
            redisTemplate = redisTemplate,
        )
    }

    // ── Existing bucket-limit tests ───────────────────────────────────────────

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
        val disabled = RateLimitFilter(
            props = RateLimitProperties(enabled = false),
            clientIpResolver = ClientIpResolver(IpSecurityProperties()),
            meterRegistry = SimpleMeterRegistry(),
            redisTemplate = redisTemplate,
        )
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

    // ── Behind-proxy IP resolution ──────────────────────────────────────

    @Test
    fun `behind proxy different XFF IPs have separate buckets`() {
        repeat(5) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
            req.remoteAddr = "127.0.0.1"
            req.addHeader("X-Forwarded-For", "203.0.113.1")
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Request ${it + 1} should succeed")
        }

        val req6 = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
        req6.remoteAddr = "127.0.0.1"
        req6.addHeader("X-Forwarded-For", "203.0.113.1")
        val res6 = MockHttpServletResponse()
        filter.doFilter(req6, res6, MockFilterChain())
        assertEquals(429, res6.status)

        val req2 = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
        req2.remoteAddr = "127.0.0.1"
        req2.addHeader("X-Forwarded-For", "203.0.113.2")
        val res2 = MockHttpServletResponse()
        filter.doFilter(req2, res2, MockFilterChain())
        assertEquals(200, res2.status)
    }

    @Test
    fun `XFF spoof ignored when remoteAddr is public`() {
        repeat(5) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
            req.remoteAddr = "203.0.113.10"
            req.addHeader("X-Forwarded-For", "1.2.3.4")
            filter.doFilter(req, MockHttpServletResponse(), MockFilterChain())
        }

        val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
        req.remoteAddr = "203.0.113.10"
        req.addHeader("X-Forwarded-For", "9.9.9.9")
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status)
    }

    @Test
    fun `otp category covers phone and email endpoints sharing one bucket`() {
        repeat(3) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
            req.remoteAddr = "127.0.0.1"
            req.addHeader("X-Forwarded-For", "203.0.113.20")
            filter.doFilter(req, MockHttpServletResponse(), MockFilterChain())
        }
        repeat(2) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/email/request")
            req.remoteAddr = "127.0.0.1"
            req.addHeader("X-Forwarded-For", "203.0.113.20")
            filter.doFilter(req, MockHttpServletResponse(), MockFilterChain())
        }

        val req = MockHttpServletRequest("POST", "/api/v1/auth/email/request")
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Forwarded-For", "203.0.113.20")
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status)
    }

    @Test
    fun `magic-link request shares the strict otp bucket, not the auth catch-all`() {
        // Magic-link request is an OTP-class credential-issue endpoint → 5/min, NOT the
        // 20/min /auth catch-all. 5 succeed, the 6th is blocked at the otp limit.
        repeat(5) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/email/magic-link/request")
            req.remoteAddr = "10.0.0.7"
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Request ${it + 1} should succeed")
        }
        val req = MockHttpServletRequest("POST", "/api/v1/auth/email/magic-link/request")
        req.remoteAddr = "10.0.0.7"
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status, "6th magic-link request should hit the 5/min otp limit")
    }

    @Test
    fun `metrics counter incremented on block`() {
        val registry = SimpleMeterRegistry()
        val testFilter = RateLimitFilter(
            props = RateLimitProperties(enabled = true, maxBuckets = 100_000, bucketTtlMinutes = 15),
            clientIpResolver = ClientIpResolver(IpSecurityProperties()),
            meterRegistry = registry,
            redisTemplate = redisTemplate,
        )

        repeat(5) {
            val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
            req.remoteAddr = "203.0.113.30"
            testFilter.doFilter(req, MockHttpServletResponse(), MockFilterChain())
        }

        val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
        req.remoteAddr = "203.0.113.30"
        val res = MockHttpServletResponse()
        testFilter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status)

        val blocked = registry.find("rate_limit_blocked_total").tag("category", "otp").counter()
        assertNotNull(blocked)
        assertEquals(1.0, blocked!!.count(), 0.001)
    }

    // --- Gift card rate limit ---

    @Test
    fun `gift card check endpoint returns 429 after 5 requests`() {
        repeat(5) {
            val req = MockHttpServletRequest("POST", "/api/v1/app/gift-cards/check")
            req.remoteAddr = "10.0.0.50"
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Gift card check request ${it + 1} should succeed")
        }

        val req = MockHttpServletRequest("POST", "/api/v1/app/gift-cards/check")
        req.remoteAddr = "10.0.0.50"
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status, "6th gift card check request should be rate-limited")
    }

    // --- Taxonomy stability ---

    @Test
    fun `booking create endpoint uses booking_create category with 5 per minute`() {
        repeat(5) {
            val req = MockHttpServletRequest("POST", "/api/v1/app/bookings")
            req.remoteAddr = "10.0.0.60"
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Booking create request ${it + 1} should succeed")
        }

        val req = MockHttpServletRequest("POST", "/api/v1/app/bookings")
        req.remoteAddr = "10.0.0.60"
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status, "6th booking create should be rate-limited")
    }

    // Первая по порядку ветка `when` выигрывает. Общий `contains("/verify")` стоял выше
    // точных веток и перехватывал их: /me/phone/verify-add получал 10/мин (600/ч)
    // вместо 10/ч, а подтверждение passkey сотрудника — `verify` вместо `mfa_mgmt`.
    @Test
    fun `phone verify-add is not shadowed by the generic verify bucket`() {
        assertEquals("phone_mgmt_request", filter.resolveCategory("/api/v1/app/me/phone/verify-add", "POST"))
    }

    @Test
    fun `staff passkey register verify is not shadowed by the generic verify bucket`() {
        assertEquals("mfa_mgmt", filter.resolveCategory("/api/v1/app/me/mfa/register/verify", "POST"))
    }

    @Test
    fun `auth verify endpoints still use the verify bucket`() {
        assertEquals("verify", filter.resolveCategory("/api/v1/auth/phone/verify", "POST"))
        assertEquals("verify", filter.resolveCategory("/api/v1/auth/email/verify", "POST"))
        assertEquals("verify", filter.resolveCategory("/api/v1/app/me/email/verify-add", "POST"))
    }

    // PR-8 — email-management OTP-issuing endpoints.
    @Test
    fun `email mgmt add resolves to email_mgmt_request category`() {
        assertEquals("email_mgmt_request", filter.resolveCategory("/api/v1/app/me/email/add", "POST"))
    }

    @Test
    fun `email mgmt change-request resolves to email_mgmt_request category`() {
        assertEquals(
            "email_mgmt_request",
            filter.resolveCategory("/api/v1/app/me/email/change-request", "POST"),
        )
    }

    @Test
    fun `email mgmt change-confirm resolves to verify category (identity-swap protection)`() {
        // Pre-PR-8 this fell into "default" (100/min) — change-confirm executes the
        // actual identity swap, so per-IP protection should match what the OTP
        // confirm path on /verify-add gets.
        assertEquals(
            "verify",
            filter.resolveCategory("/api/v1/app/me/email/change-confirm", "POST"),
        )
    }

    @Test
    fun `csv export endpoint uses csv_export category with 1 per hour`() {
        val req1 = MockHttpServletRequest("GET", "/api/v1/admin/audit/export")
        req1.remoteAddr = "10.0.0.70"
        val res1 = MockHttpServletResponse()
        filter.doFilter(req1, res1, MockFilterChain())
        assertEquals(200, res1.status)

        val req2 = MockHttpServletRequest("GET", "/api/v1/admin/audit/export")
        req2.remoteAddr = "10.0.0.70"
        val res2 = MockHttpServletResponse()
        filter.doFilter(req2, res2, MockFilterChain())
        assertEquals(429, res2.status, "2nd csv export should be rate-limited (1/hr)")
    }

    @Test
    fun `public reviews showcase resolves to its own category, not the default bucket`() {
        assertEquals("public_reviews_showcase", filter.resolveCategory("/api/v1/public/reviews/showcase", "GET"))
    }

    @Test
    fun `seo landing aggregates resolve to their own category, not the default bucket`() {
        assertEquals("landing_aggregates", filter.resolveCategory("/api/v1/public/landings/summary", "GET"))
    }

    @Test
    fun `push register and unregister resolve to push_register category, not default`() {
        assertEquals("push_register", filter.resolveCategory("/api/v1/app/push/register", "POST"))
        assertEquals("push_register", filter.resolveCategory("/api/v1/app/push/unregister", "DELETE"))
    }

    @Test
    fun `public reviews showcase returns 429 after 20 requests`() {
        repeat(20) {
            val req = MockHttpServletRequest("GET", "/api/v1/public/reviews/showcase")
            req.remoteAddr = "10.0.0.61"
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status, "Showcase request ${it + 1} should succeed")
        }
        val req = MockHttpServletRequest("GET", "/api/v1/public/reviews/showcase")
        req.remoteAddr = "10.0.0.61"
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(429, res.status, "21st showcase request should be rate-limited (20/min)")
    }

    @Test
    fun `public reviews showcase fails open when Redis is down (public read, not security-critical)`() {
        redisTemplate.stubIncrementInWindow { _, _ -> throw RuntimeException("Redis down") }
        val req = MockHttpServletRequest("GET", "/api/v1/public/reviews/showcase")
        req.remoteAddr = "10.0.0.62"
        val res = MockHttpServletResponse()
        filter.doFilter(req, res, MockFilterChain())
        assertEquals(200, res.status, "Showcase must fail-OPEN — a Redis blip must not kill the public marketing page")
    }

    // --- Redis failure → fail-closed for security-critical, fail-open for non-critical ---

    @Test
    fun `redis failure allows request through (fail-open)`() {
        redisTemplate.stubIncrementInWindow { _, _ -> throw RuntimeException("Redis down") }

        // Security-critical category (otp) → fail-CLOSED → 503
        val criticalReq = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
        criticalReq.remoteAddr = "10.0.0.80"
        val criticalRes = MockHttpServletResponse()
        filter.doFilter(criticalReq, criticalRes, MockFilterChain())
        assertEquals(503, criticalRes.status, "Security-critical otp category must fail-closed (503) when Redis is down")

        // Non-critical category (default) → fail-open → 200
        val nonCriticalReq = MockHttpServletRequest("GET", "/api/v1/public/masters")
        nonCriticalReq.remoteAddr = "10.0.0.81"
        val nonCriticalRes = MockHttpServletResponse()
        filter.doFilter(nonCriticalReq, nonCriticalRes, MockFilterChain())
        assertEquals(200, nonCriticalRes.status, "Non-critical category must fail-open (200) when Redis is down")
    }

    // --- EXPIRE is set on first increment ---

    @Test
    fun `expire is set on first request for a key`() {
        val req = MockHttpServletRequest("POST", "/api/v1/auth/phone/request")
        req.remoteAddr = "10.0.0.90"
        filter.doFilter(req, MockHttpServletResponse(), MockFilterChain())

        redisTemplate.verifyIncrementInWindow("rate_limit:otp:10.0.0.90", Duration.ofMinutes(1))
    }

    // --- geo_detect: trusted internal X-Qleex-Geo-IP keys per real client IP ---

    @Test
    fun `geo_detect keys on X-Qleex-Geo-IP from a trusted-proxy connection`() {
        // Middleware-relayed call: remoteAddr is loopback, X-Qleex-Geo-IP carries
        // the real client IP. Without the dedicated resolution path the bucket
        // would key on `127.0.0.1` and self-throttle the entire site.
        val req = MockHttpServletRequest("GET", "/api/v1/public/cities/detect")
        req.remoteAddr = "127.0.0.1"
        req.addHeader("X-Qleex-Geo-IP", "203.0.113.123")
        filter.doFilter(req, MockHttpServletResponse(), MockFilterChain())

        redisTemplate.verifyIncrementInWindow("rate_limit:geo_detect:203.0.113.123", Duration.ofMinutes(1))
    }

    @Test
    fun `geo_detect ignores X-Qleex-Geo-IP from a public-IP connection`() {
        // External attacker hits /detect directly (Nginx-strip misconfigured)
        // and forges X-Qleex-Geo-IP. Header MUST NOT be honored.
        val req = MockHttpServletRequest("GET", "/api/v1/public/cities/detect")
        req.remoteAddr = "198.51.100.5"
        req.addHeader("X-Qleex-Geo-IP", "8.8.8.8")
        filter.doFilter(req, MockHttpServletResponse(), MockFilterChain())

        redisTemplate.verifyIncrementInWindow("rate_limit:geo_detect:198.51.100.5", Duration.ofMinutes(1))
    }

    @Test
    fun `geo_detect different real client IPs over loopback have separate buckets`() {
        // The bug we are guarding against: previously every middleware-relayed
        // call hashed to `rate_limit:geo_detect:127.0.0.1`, which meant 30/min
        // for the whole site. Now two distinct real-client IPs get distinct
        // buckets, so 31 visitors from different IPs don't trigger 429.
        repeat(30) {
            val req = MockHttpServletRequest("GET", "/api/v1/public/cities/detect")
            req.remoteAddr = "127.0.0.1"
            req.addHeader("X-Qleex-Geo-IP", "203.0.113.40")
            val res = MockHttpServletResponse()
            filter.doFilter(req, res, MockFilterChain())
            assertEquals(200, res.status)
        }

        // 30 from .40 — exhausted. Same loopback peer, different real client = OK.
        val other = MockHttpServletRequest("GET", "/api/v1/public/cities/detect")
        other.remoteAddr = "127.0.0.1"
        other.addHeader("X-Qleex-Geo-IP", "203.0.113.41")
        val otherRes = MockHttpServletResponse()
        filter.doFilter(other, otherRes, MockFilterChain())
        assertEquals(200, otherRes.status)

        // 31st call from .40 — blocked.
        val again = MockHttpServletRequest("GET", "/api/v1/public/cities/detect")
        again.remoteAddr = "127.0.0.1"
        again.addHeader("X-Qleex-Geo-IP", "203.0.113.40")
        val againRes = MockHttpServletResponse()
        filter.doFilter(again, againRes, MockFilterChain())
        assertEquals(429, againRes.status)
    }
}
