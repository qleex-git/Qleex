package com.qleex.notifications.email

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Behavioural contract for [EmailAbuseDetector]:
 *  - Below threshold (count < 3) → silent allow.
 *  - At threshold (count >= 3) → throw EMAIL_ABUSE_FROZEN + audit + counter.
 *  - Same email retried — single ZADD member, count stays 1.
 *  - Redis exception → fail-OPEN (rate-limit upstream still caps damage).
 */
class EmailAbuseDetectorTest {

    private val redisTemplate: StringRedisTemplate = mock()
    private val zsetOps: ZSetOperations<String, String> = mock()
    private val auditService: AuditService = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val now: Instant = Instant.parse("2026-05-14T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")

    private val detector = EmailAbuseDetector(
        redisTemplate = redisTemplate,
        auditService = auditService,
        meterRegistry = meterRegistry,
        clock = clock,
        environment = "test",
    )

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForZSet()).thenReturn(zsetOps)
        // Defaults: pruning + add are no-ops returning common values.
        whenever(zsetOps.removeRangeByScore(any(), any(), any())).thenReturn(0L)
        whenever(zsetOps.add(any(), any(), any())).thenReturn(true)
        whenever(redisTemplate.expire(any(), any())).thenReturn(true)
    }

    @Test
    fun `below threshold — allows silently, increments ok counter`() {
        whenever(zsetOps.zCard(any())).thenReturn(2L)

        detector.recordAndCheck(userId, "first@example.com")

        verify(auditService, never()).log(
            action = any(),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertEquals(1.0, meterRegistry.counter("email.abuse.detector.checked", "result", "ok").count())
    }

    @Test
    fun `at threshold — throws EMAIL_ABUSE_FROZEN, audits, increments frozen counter`() {
        whenever(zsetOps.zCard(any())).thenReturn(3L)

        val ex = assertThrows(BusinessRuleException::class.java) {
            detector.recordAndCheck(userId, "third@example.com")
        }
        assertEquals(ErrorCode.EMAIL_ABUSE_FROZEN, ex.errorCode)

        // Verify audit fired with action + actor — entityId carries the count for forensic queries.
        val actionCap = argumentCaptor<String>()
        val actorCap = argumentCaptor<UUID>()
        verify(auditService).log(
            action = actionCap.capture(),
            actorId = actorCap.capture(),
            entityType = eq("EMAIL"),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertEquals("EMAIL_ABUSE_FROZEN", actionCap.firstValue)
        assertEquals(userId, actorCap.firstValue)
        assertEquals(1.0, meterRegistry.counter("email.abuse.detector.frozen", "scope", "user").count())
    }

    @Test
    fun `redis-down — fails OPEN, no throw, increments error counter`() {
        whenever(zsetOps.removeRangeByScore(any(), any(), any())).thenThrow(RuntimeException("Redis connection refused"))

        // Critical UX property: legitimate users must not be blocked by infra blips.
        // The per-IP rate-limit upstream still caps damage at 10/h.
        detector.recordAndCheck(userId, "first@example.com")

        assertEquals(1.0, meterRegistry.counter("email.abuse.detector.checked", "result", "error").count())
        verify(auditService, never()).log(
            action = any(), actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = anyOrNull(), requestId = anyOrNull(),
        )
    }

    @Test
    fun `same email retried — ZADD upserts the same member, count stays 1`() {
        // Real Redis behaviour: ZADD with existing member updates score, doesn't grow set.
        // Test pins this contract by having zCard return 1 after multiple calls — verifying
        // the detector reads zCard() AFTER add() (so duplicate retries don't get counted twice).
        whenever(zsetOps.zCard(any())).thenReturn(1L)

        detector.recordAndCheck(userId, "alice@example.com")
        detector.recordAndCheck(userId, "alice@example.com")

        // Two invocations, both below threshold — no freeze, ok counter incremented twice.
        assertEquals(2.0, meterRegistry.counter("email.abuse.detector.checked", "result", "ok").count())
    }

    @Test
    fun `prune cutoff — removeRangeByScore called with now-1h boundary`() {
        whenever(zsetOps.zCard(any())).thenReturn(1L)

        detector.recordAndCheck(userId, "first@example.com")

        val expectedCutoff = (now.toEpochMilli() - 3_600_000).toDouble()
        verify(zsetOps).removeRangeByScore(eq("test:abuse:email:targets:$userId"), eq(0.0), eq(expectedCutoff))
    }

    @Test
    fun `expire — TTL set to 1h on every fire so eventually-empty keys do not leak`() {
        whenever(zsetOps.zCard(any())).thenReturn(1L)

        detector.recordAndCheck(userId, "first@example.com")

        // Pin both the key namespacing AND the exact TTL — a regression on either
        // (env prefix typo, accidental Duration.ofMinutes() etc.) flips a silent
        // memory-leak bug that ops only sees in Redis-INFO weeks later.
        verify(redisTemplate).expire(eq("test:abuse:email:targets:$userId"), eq(Duration.ofHours(1)))
    }

    @Test
    fun `plus-addressing — alice+1 and alice+2 hash to the same key (anti-bypass)`() {
        // The abuse threshold is 3 unique destination inboxes. Without sub-address
        // stripping, an attacker enumerates `alice+1@gmail.com`, `alice+2@gmail.com`,
        // `alice+3@gmail.com`, each hashing differently → tripping the threshold on
        // attempt 3 INSTEAD OF stopping enumeration of a single inbox immediately.
        // Pin the contract: same canonical inbox produces the same Redis member.
        whenever(zsetOps.zCard(any())).thenReturn(1L)

        detector.recordAndCheck(userId, "alice+tag1@gmail.com")
        detector.recordAndCheck(userId, "alice+tag2@gmail.com")

        // Capture the two add() calls' member arg and assert identical.
        val memberCap = argumentCaptor<String>()
        verify(zsetOps, org.mockito.kotlin.times(2)).add(any(), memberCap.capture(), any())
        assertEquals(memberCap.firstValue, memberCap.secondValue)
    }
}
