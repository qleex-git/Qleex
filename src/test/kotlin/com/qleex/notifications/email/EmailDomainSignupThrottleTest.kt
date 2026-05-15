package com.qleex.notifications.email

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Behavioural contract for [EmailDomainSignupThrottle] (PR-30 §9.2):
 *  - Exempt domains (gmail/yandex/mail.ru/etc.) bypass the throttle entirely.
 *  - Non-exempt domain below threshold → silent allow.
 *  - Non-exempt domain at threshold → throw EMAIL_DOMAIN_THROTTLED + counter.
 *  - Plus-addressing canonicalised so `a+1@x` and `a+2@x` count as one.
 *  - Redis exception → fail-OPEN (per-IP rate-limit upstream caps damage).
 *  - Malformed email (no `@`) → silent no-op (validation is the DTO's job).
 */
class EmailDomainSignupThrottleTest {

    private val redisTemplate: StringRedisTemplate = mock()
    private val zsetOps: ZSetOperations<String, String> = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val now: Instant = Instant.parse("2026-05-15T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val throttle = EmailDomainSignupThrottle(
        redisTemplate = redisTemplate,
        meterRegistry = meterRegistry,
        clock = clock,
        environment = "test",
    )

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForZSet()).thenReturn(zsetOps)
        whenever(zsetOps.removeRangeByScore(any(), any(), any())).thenReturn(0L)
        whenever(zsetOps.add(any(), any(), any())).thenReturn(true)
        whenever(redisTemplate.expire(any(), any())).thenReturn(true)
    }

    @Test
    fun `exempt domain (gmail) bypasses throttle entirely — Redis never touched`() {
        // Gmail is the dominant consumer provider; throttling it would
        // false-positive every busy hour. The bypass MUST avoid the
        // Redis round-trip too — otherwise we'd waste 100% of the
        // signup volume on a no-op call.
        throttle.recordAndCheck("user@gmail.com")

        verify(redisTemplate, never()).opsForZSet()
        assertEquals(1.0, meterRegistry.counter(EmailDomainSignupThrottle.METRIC_CHECKED, "result", "exempt").count())
    }

    @Test
    fun `exempt domain match is case-insensitive (Gmail vs gmail)`() {
        // The DTO Pattern allows uppercase, but our exempt-set is
        // lowercase. The canonicalizer lowercases before lookup so
        // `User@GMAIL.com` still bypasses correctly.
        throttle.recordAndCheck("User@GMAIL.com")

        verify(redisTemplate, never()).opsForZSet()
    }

    @Test
    fun `Yandex domain (RU-market dominant) is exempt`() {
        // Russian-market users — yandex.ru is as common here as
        // gmail.com globally. Pinning explicitly so a future cleanup
        // accidentally dropping it from EXEMPT_DOMAINS gets caught.
        throttle.recordAndCheck("user@yandex.ru")

        verify(redisTemplate, never()).opsForZSet()
    }

    @Test
    fun `non-exempt domain below threshold — allows silently, OK counter increments`() {
        whenever(zsetOps.zCard(any())).thenReturn(5L)

        throttle.recordAndCheck("first@niche-corp.example")

        assertEquals(1.0, meterRegistry.counter(EmailDomainSignupThrottle.METRIC_CHECKED, "result", "ok").count())
        // Production code always tags throttled with domain_bucket, so an
        // untagged counter lookup would silently create + assert against
        // a different meter (always 0). Iterate over every counter that
        // shares the throttled name regardless of tags.
        val throttledTotal = meterRegistry.find(EmailDomainSignupThrottle.METRIC_THROTTLED)
            .counters().sumOf { it.count() }
        assertEquals(0.0, throttledTotal)
    }

    @Test
    fun `non-exempt domain at threshold — throws EMAIL_DOMAIN_THROTTLED + throttled counter increments`() {
        // 10th attempt itself trips the freeze (inclusive comparison).
        whenever(zsetOps.zCard(any())).thenReturn(EmailDomainSignupThrottle.SIGNUPS_PER_DOMAIN_PER_HOUR)

        val ex = assertThrows(BusinessRuleException::class.java) {
            throttle.recordAndCheck("attacker10@niche-corp.example")
        }
        assertEquals(ErrorCode.EMAIL_DOMAIN_THROTTLED, ex.errorCode)
        assertEquals(1.0, meterRegistry.counter(EmailDomainSignupThrottle.METRIC_THROTTLED, "domain_bucket", "other").count())
    }

    @Test
    fun `Redis key is namespaced per environment to keep dev_staging_prod state separate`() {
        whenever(zsetOps.zCard(any())).thenReturn(0L)

        throttle.recordAndCheck("first@niche-corp.example")

        argumentCaptor<String>().apply {
            verify(zsetOps).add(capture(), any(), any())
            assertEquals("test:throttle:email:domain:niche-corp.example", firstValue)
        }
    }

    @Test
    fun `plus-addressing canonicalised — a+1@x and a+2@x count as one`() {
        // The local-part canonicalisation MUST match EmailAbuseDetector's —
        // a future drift would create the surprising case where the two
        // detectors counted the same signup differently.
        whenever(zsetOps.zCard(any())).thenReturn(0L)

        throttle.recordAndCheck("alice+offer1@niche-corp.example")

        argumentCaptor<String>().apply {
            verify(zsetOps).add(any(), capture(), any())
            val firstHash = firstValue
            // Reset and send the second variant — same canonical form
            // means same SHA-256 hash → same ZSET member → ZCARD stays at 1.
            throttle.recordAndCheck("alice+offer2@niche-corp.example")
            verify(zsetOps, org.mockito.kotlin.times(2)).add(any(), eq(firstHash), any())
        }
    }

    @Test
    fun `Redis exception fails OPEN — no throttle exception thrown, errors counter increments`() {
        // Critical: a Redis blip MUST NOT block legitimate signups. The
        // per-IP rate-limit (upstream RateLimitFilter at 10/h) and the
        // per-user EmailAbuseDetector still cap damage during the outage.
        whenever(zsetOps.zCard(any())).thenThrow(RuntimeException("redis unreachable"))

        // No exception expected.
        throttle.recordAndCheck("user@niche-corp.example")

        assertEquals(1.0, meterRegistry.counter(EmailDomainSignupThrottle.METRIC_ERRORS).count())
    }

    @Test
    fun `malformed email (no at-sign) is a silent no-op — validation is the DTO's job`() {
        throttle.recordAndCheck("not-an-email")

        verify(redisTemplate, never()).opsForZSet()
    }

    @Test
    fun `email ending in at-sign is a silent no-op (extracts no domain)`() {
        throttle.recordAndCheck("user@")

        verify(redisTemplate, never()).opsForZSet()
    }

    @Test
    fun `RU TLD bucket fires on the throttled metric tag (operator triage)`() {
        // The bucket tag lets ops triage "did the spike come from .ru,
        // .com, or other TLDs" without high-cardinality raw-domain tags.
        whenever(zsetOps.zCard(any())).thenReturn(EmailDomainSignupThrottle.SIGNUPS_PER_DOMAIN_PER_HOUR)

        assertThrows(BusinessRuleException::class.java) {
            throttle.recordAndCheck("attacker@some-ru-domain.ru")
        }

        assertEquals(1.0, meterRegistry.counter(EmailDomainSignupThrottle.METRIC_THROTTLED, "domain_bucket", "ru_tld").count())
    }

    @Test
    fun `EXEMPT_DOMAINS includes the documented top-20 consumer providers`() {
        // Pin the exempt-list contents so a future cleanup accidentally
        // removing gmail/yandex/etc. fails fast. We check the critical
        // ones explicitly rather than the full set — adding a domain is
        // intentional and shouldn't fail this test; removing one of the
        // big-five should.
        val mustBeExempt = setOf(
            "gmail.com", "yandex.ru", "mail.ru", "outlook.com",
            "icloud.com", "proton.me",
        )
        for (domain in mustBeExempt) {
            assertEquals(true, domain in EmailDomainSignupThrottle.EXEMPT_DOMAINS) {
                "$domain MUST stay in EXEMPT_DOMAINS — accidental removal would " +
                    "false-positive throttle thousands of legitimate signups per hour"
            }
        }
    }
}
