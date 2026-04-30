package com.qleex.audit.chain

import com.qleex.audit.AuditEvent
import com.qleex.audit.AuditRepository
import com.qleex.audit.AuditService
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.fixtures.TestIdHelper
import com.qleex.storage.StorageService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuditHashSealSchedulerTest {

    @Mock lateinit var auditRepository: AuditRepository

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var storageService: StorageService

    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
    private val objectMapper: ObjectMapper = JsonMapper.builder().build()
    private val fixedNow: Instant = Instant.parse("2026-04-28T03:30:00Z")
    private val clock: Clock = Clock.fixed(fixedNow, ZoneOffset.UTC)

    private fun newScheduler(
        enabled: Boolean = true,
        sealBucket: String = "qleex-cold-backups",
        keyPrefix: String = "audit-heads",
    ): AuditHashSealScheduler {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        val scheduler = AuditHashSealScheduler(
            auditRepository, auditService, storageService, executor, meterRegistry, objectMapper, clock,
            sealEnabled = enabled,
            sealBucket = sealBucket,
            keyPrefix = keyPrefix,
        )
        scheduler.validateConfig()
        return scheduler
    }

    private fun headEvent(
        currentHash: String? = "abc123def456",
        prevHash: String? = "0000000000000000",
    ): AuditEvent {
        val event = AuditEvent(
            action = "PAYMENT_CAPTURED",
            createdAt = Instant.parse("2026-04-28T02:00:00Z"),
        )
        TestIdHelper.setId(event, UUID.fromString("11111111-1111-1111-1111-111111111111"))
        // current_hash + prev_hash через reflection — they're insertable=false и обычно set'ятся PG.
        AuditEvent::class.java.getDeclaredField("currentHash").apply {
            isAccessible = true; set(event, currentHash)
        }
        AuditEvent::class.java.getDeclaredField("prevHash").apply {
            isAccessible = true; set(event, prevHash)
        }
        return event
    }

    // ── feature-flag / configuration ─────────────────────────────────

    @Test
    fun `seal disabled by flag does nothing`() {
        val scheduler = newScheduler(enabled = false)

        scheduler.seal()

        verifyNoInteractions(auditRepository, storageService, auditService)
    }

    @Test
    fun `validateConfig fails when seal-enabled=true but seal-bucket blank`() {
        val ex = assertThrows(IllegalArgumentException::class.java) {
            // bypass newScheduler() helper — нужно вызвать validateConfig напрямую.
            val s = AuditHashSealScheduler(
                auditRepository, auditService, storageService, executor, meterRegistry, objectMapper, clock,
                sealEnabled = true,
                sealBucket = "",
                keyPrefix = "audit-heads",
            )
            s.validateConfig()
        }
        assertTrue(ex.message!!.contains("seal-bucket must be set"))
    }

    @Test
    fun `validateConfig accepts blank bucket when seal disabled`() {
        // С отключённым seal — bucket не нужен. Должен пройти.
        val s = AuditHashSealScheduler(
            auditRepository, auditService, storageService, executor, meterRegistry, objectMapper, clock,
            sealEnabled = false,
            sealBucket = "",
            keyPrefix = "audit-heads",
        )
        s.validateConfig() // no throw
    }

    @Test
    fun `validateConfig rejects keyPrefix with disallowed chars`() {
        val ex = assertThrows(IllegalArgumentException::class.java) {
            AuditHashSealScheduler(
                auditRepository, auditService, storageService, executor, meterRegistry, objectMapper, clock,
                sealEnabled = false,
                sealBucket = "",
                keyPrefix = "audit\"heads", // double-quote — потенциальный injection vector
            ).validateConfig()
        }
        assertTrue(ex.message!!.contains("Invalid app.audit.seal-key-prefix"))
    }

    @Test
    fun `seal with empty audit_events skips upload`() {
        val scheduler = newScheduler()
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(null)

        scheduler.seal()

        verify(storageService, never()).uploadObjectToBucket(any(), any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("audit.seal.skipped", "reason", "empty").count(), 0.01)
    }

    // ── null-hash guards ─────────────────────────────────────────────

    @Test
    fun `seal aborts and increments null_hash counter when head currentHash is null`() {
        val scheduler = newScheduler()
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc())
            .thenReturn(headEvent(currentHash = null))

        scheduler.seal()

        verify(storageService, never()).uploadObjectToBucket(any(), any(), any(), any())
        verifyNoInteractions(auditService)
        assertEquals(1.0, meterRegistry.counter("audit.seal.skipped", "reason", "null_hash").count(), 0.01)
    }

    @Test
    fun `seal aborts and increments null_prev_hash counter when head prevHash is null`() {
        val scheduler = newScheduler()
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc())
            .thenReturn(headEvent(prevHash = null))

        scheduler.seal()

        verify(storageService, never()).uploadObjectToBucket(any(), any(), any(), any())
        verifyNoInteractions(auditService)
        assertEquals(1.0, meterRegistry.counter("audit.seal.skipped", "reason", "null_prev_hash").count(), 0.01)
    }

    // ── upload + audit-trail ─────────────────────────────────────────

    @Test
    fun `seal uploads JSON to configured bucket with expected key`() {
        val scheduler = newScheduler(sealBucket = "qleex-cold-backups")
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(headEvent())
        whenever(auditRepository.countSince(any())).thenReturn(42L)

        scheduler.seal()

        val bucketCaptor = argumentCaptor<String>()
        val keyCaptor = argumentCaptor<String>()
        val bytesCaptor = argumentCaptor<ByteArray>()
        val ctCaptor = argumentCaptor<String>()
        verify(storageService).uploadObjectToBucket(
            bucketCaptor.capture(), keyCaptor.capture(), bytesCaptor.capture(), ctCaptor.capture(),
        )
        assertEquals("qleex-cold-backups", bucketCaptor.firstValue)
        assertEquals("audit-heads/2026-04-28.json", keyCaptor.firstValue)
        assertEquals("application/json", ctCaptor.firstValue)

        // Parse JSON via Jackson — strict, не string-contains.
        val parsed = objectMapper.readTree(bytesCaptor.firstValue)
        assertEquals("2026-04-28", parsed.get("date").asString())
        assertEquals("abc123def456", parsed.get("head_hash").asString())
        assertEquals(42, parsed.get("count_24h").asInt())
        assertEquals("sha256", parsed.get("algorithm").asString())
    }

    @Test
    fun `seal logs AUDIT_HEAD_SEALED audit event with bucket in metadata`() {
        val scheduler = newScheduler(sealBucket = "qleex-cold-backups")
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(headEvent())
        whenever(auditRepository.countSince(any())).thenReturn(7L)

        scheduler.seal()

        verify(auditService).log(
            action = eq("AUDIT_HEAD_SEALED"),
            actorId = isNull(),
            entityType = eq("audit_chain_head"),
            entityId = eq("11111111-1111-1111-1111-111111111111"),
            metadata = argThat {
                val m = objectMapper.readTree(this)
                m.get("head_hash").asString() == "abc123def456" &&
                    m.get("count_24h").asInt() == 7 &&
                    m.get("bucket").asString() == "qleex-cold-backups"
            },
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
        assertEquals(1.0, meterRegistry.counter("audit.seal.success").count(), 0.01)
    }

    @Test
    fun `seal records failure metric on storage exception`() {
        val scheduler = newScheduler()
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(headEvent())
        whenever(auditRepository.countSince(any())).thenReturn(0L)
        whenever(storageService.uploadObjectToBucket(any(), any(), any(), any()))
            .thenThrow(RuntimeException("S3 down"))

        assertThrows(RuntimeException::class.java) { scheduler.seal() }
        assertEquals(1.0, meterRegistry.counter("audit.seal.failed", "reason", "upload").count(), 0.01)
    }

    // ── PITR continuity check ───────────────────────────────────────

    @Test
    fun `verifyChainContinuity skips when seal disabled`() {
        val scheduler = newScheduler(enabled = false, sealBucket = "")

        scheduler.verifyChainContinuity()

        verifyNoInteractions(storageService, auditRepository)
    }

    @Test
    fun `verifyChainContinuity logs INFO when bucket has no prior seals`() {
        val scheduler = newScheduler()
        whenever(storageService.listObjectKeys(any(), any())).thenReturn(emptyList())

        scheduler.verifyChainContinuity()

        verify(storageService).listObjectKeys("qleex-cold-backups", "audit-heads/")
        verify(storageService, never()).downloadObjectFromBucket(any(), any())
    }

    @Test
    fun `verifyChainContinuity flags PITR break when live head older than sealed head`() {
        val scheduler = newScheduler()
        // Sealed head был от 2026-04-27. Live head — 2026-04-25 (после PITR rollback на 2 дня назад).
        val sealedJson = """{"head_hash":"sealed-hash","head_created_at":"2026-04-27T12:00:00Z"}"""
        whenever(storageService.listObjectKeys(any(), any())).thenReturn(listOf("audit-heads/2026-04-27.json"))
        whenever(storageService.downloadObjectFromBucket(any(), any())).thenReturn(sealedJson.toByteArray())
        val olderLive = AuditEvent(action = "X", createdAt = Instant.parse("2026-04-25T10:00:00Z"))
        TestIdHelper.setId(olderLive, UUID.randomUUID())
        AuditEvent::class.java.getDeclaredField("currentHash").apply {
            isAccessible = true; set(olderLive, "live-hash-but-older")
        }
        AuditEvent::class.java.getDeclaredField("prevHash").apply {
            isAccessible = true; set(olderLive, "prev-live")
        }
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(olderLive)

        scheduler.verifyChainContinuity()

        assertEquals(1.0, meterRegistry.counter("audit.chain.pitr_break_suspected").count(), 0.01)
    }

    @Test
    fun `verifyChainContinuity OK when live head newer than sealed head`() {
        val scheduler = newScheduler()
        val sealedJson = """{"head_hash":"sealed-hash","head_created_at":"2026-04-27T12:00:00Z"}"""
        whenever(storageService.listObjectKeys(any(), any())).thenReturn(listOf("audit-heads/2026-04-27.json"))
        whenever(storageService.downloadObjectFromBucket(any(), any())).thenReturn(sealedJson.toByteArray())
        val newerLive = AuditEvent(action = "X", createdAt = Instant.parse("2026-04-28T01:00:00Z"))
        TestIdHelper.setId(newerLive, UUID.randomUUID())
        AuditEvent::class.java.getDeclaredField("currentHash").apply {
            isAccessible = true; set(newerLive, "newer-live-hash")
        }
        AuditEvent::class.java.getDeclaredField("prevHash").apply {
            isAccessible = true; set(newerLive, "prev")
        }
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(newerLive)

        scheduler.verifyChainContinuity()

        assertEquals(0.0, meterRegistry.counter("audit.chain.pitr_break_suspected").count(), 0.01)
    }

    @Test
    fun `verifyChainContinuity records counter on storage error (graceful)`() {
        val scheduler = newScheduler()
        whenever(storageService.listObjectKeys(any(), any())).thenThrow(RuntimeException("S3 unreachable"))

        // Не должен fail-fast — это startup hook, не блокируем app.
        scheduler.verifyChainContinuity()

        assertEquals(1.0, meterRegistry.counter("audit.chain.continuity_check_failed").count(), 0.01)
    }
}
